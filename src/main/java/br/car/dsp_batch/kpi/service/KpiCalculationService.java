package br.car.dsp_batch.kpi.service;

import br.car.dsp_batch.geometry.GeometrySql;
import br.car.dsp_batch.kpi.config.ThemeKpiConfig;
import br.car.dsp_batch.kpi.conversion.AreaUnitConverter;
import br.car.dsp_batch.kpi.ddl.KpiMeasureTableDdlBuilder;
import br.car.dsp_batch.layer.config.LayerConfig;
import br.car.dsp_batch.layer.introspection.SchemaIntrospectionService;
import br.car.dsp_batch.layer.metadata.QualifiedTable;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;

/**
 * Calculates theme KPI areas from geo-target geometries and persists them on the business database.
 * AOI {@code area} is written during the AOI upsert, not here.
 */
@Slf4j
@Service
public class KpiCalculationService {

    static final int THEME_FETCH_SIZE = 1000;

    private final JdbcTemplate targetJdbcTemplate;
    private final JdbcTemplate geoTargetJdbcTemplate;
    private final TransactionTemplate targetTransaction;
    private final TransactionTemplate geoTargetReadTransaction;
    private final SchemaIntrospectionService schemaIntrospectionService;
    private final KpiMeasureTableDdlBuilder ddlBuilder;

    public KpiCalculationService(
            @Qualifier("targetJdbcTemplate") JdbcTemplate targetJdbcTemplate,
            @Qualifier("geoTargetJdbcTemplate") JdbcTemplate geoTargetJdbcTemplate,
            @Qualifier("targetTransactionManager") PlatformTransactionManager targetTransactionManager,
            @Qualifier("geoTargetTransactionManager") PlatformTransactionManager geoTargetTransactionManager,
            SchemaIntrospectionService schemaIntrospectionService,
            KpiMeasureTableDdlBuilder ddlBuilder) {
        this.targetJdbcTemplate = targetJdbcTemplate;
        this.geoTargetJdbcTemplate = geoTargetJdbcTemplate;
        this.targetTransaction = new TransactionTemplate(targetTransactionManager);
        this.geoTargetReadTransaction = new TransactionTemplate(geoTargetTransactionManager);
        this.geoTargetReadTransaction.setReadOnly(true);
        this.schemaIntrospectionService = schemaIntrospectionService;
        this.ddlBuilder = ddlBuilder;
    }

    public void ensureKpiMeasureTable() {
        for (String statement : ddlBuilder.buildStatements()) {
            log.debug("Executing KPI DDL: {}", statement);
            targetJdbcTemplate.execute(statement);
        }
    }

    public void calculateAndPersist(List<ThemeKpiConfig> themes) {
        ensureKpiMeasureTable();
        List<ThemeKpiConfig> configured = themes == null ? List.of() : themes;
        for (ThemeKpiConfig theme : configured) {
            persistThemeMeasures(theme);
        }
        deleteThemesLeftConfiguration(configured);
        refreshTotalizerMaterializedViews();
    }

    private void persistThemeMeasures(ThemeKpiConfig theme) {
        String layerName = theme.resolveLayerName();
        LayerConfig layerRef = new LayerConfig();
        layerRef.setLayerName(layerName);
        QualifiedTable layerTable = layerRef.resolveTargetTable();

        if (!schemaIntrospectionService.tableExists(geoTargetJdbcTemplate, layerTable)) {
            throw new IllegalStateException(
                    "Geo-target table " + layerTable.qualified()
                            + " not found for KPI layer-name '" + layerName
                            + "'. Ensure batch.layers migration created the layer table or disable the KPI.");
        }

        String selectSql = themeAggregateSql(layerTable.qualified());
        String unit = theme.resolveUnitOfMeasurement();

        targetTransaction.executeWithoutResult(status -> {
            int deleted = targetJdbcTemplate.update(
                    "DELETE FROM dsp.kpi_measure WHERE kpi_name = ?", layerName);
            int written = streamThemeMeasures(selectSql, layerName, unit);
            log.info(
                    "Persisted {} KPI measure(s) for layer '{}' (replaced {})",
                    written, layerName, deleted);
        });
    }

    private int streamThemeMeasures(String selectSql, String layerName, String unit) {
        Integer written = geoTargetReadTransaction.execute(readStatus -> {
            ResultSetExtractor<Integer> extractor = rows -> insertStream(rows, layerName, unit);
            return geoTargetJdbcTemplate.query(statementCreator(selectSql), extractor);
        });
        return written == null ? 0 : written;
    }

    private int insertStream(ResultSet rows, String layerName, String unit) throws java.sql.SQLException {
        String insertSql = "INSERT INTO dsp.kpi_measure (area_of_interest_id, value, kpi_name) VALUES (?, ?, ?)";
        List<Object[]> batch = new ArrayList<>(THEME_FETCH_SIZE);
        int written = 0;
        while (rows.next()) {
            BigDecimal areaM2 = toBigDecimal(rows.getObject("area_m2"));
            BigDecimal converted = AreaUnitConverter.fromSquareMetres(areaM2, unit);
            batch.add(new Object[] {
                    rows.getString("area_of_interest_id"),
                    converted,
                    layerName
            });
            if (batch.size() >= THEME_FETCH_SIZE) {
                flushInserts(insertSql, batch);
                written += batch.size();
                batch.clear();
            }
        }
        if (!batch.isEmpty()) {
            flushInserts(insertSql, batch);
            written += batch.size();
        }
        return written;
    }

    private void flushInserts(String insertSql, List<Object[]> batch) {
        targetJdbcTemplate.batchUpdate(insertSql, batch, batch.size(), (ps, row) -> {
            ps.setString(1, (String) row[0]);
            ps.setBigDecimal(2, (BigDecimal) row[1]);
            ps.setString(3, (String) row[2]);
        });
    }

    static PreparedStatementCreator statementCreator(String selectSql) {
        return connection -> {
            PreparedStatement statement = connection.prepareStatement(selectSql);
            statement.setFetchSize(THEME_FETCH_SIZE);
            return statement;
        };
    }

    static String themeAggregateSql(String qualifiedLayerTable) {
        String geomColumn = quote(LayerConfig.GEOMETRY_COLUMN);
        String aoiColumn = quote(LayerConfig.AREA_OF_INTEREST_ID_COLUMN);
        String areaExpr = "COALESCE(SUM("
                + GeometrySql.areaGeographySquareMetres(geomColumn) + "), 0)";
        return "SELECT " + aoiColumn + " AS area_of_interest_id, " + areaExpr + " AS area_m2 "
                + "FROM " + qualifiedLayerTable
                + " WHERE " + aoiColumn + " IS NOT NULL "
                + "AND " + GeometrySql.validNonEmptyPredicate(geomColumn)
                + " GROUP BY " + aoiColumn;
    }

    private void deleteThemesLeftConfiguration(List<ThemeKpiConfig> themes) {
        List<String> names = themes.stream().map(ThemeKpiConfig::resolveLayerName).toList();
        targetTransaction.executeWithoutResult(status -> {
            if (names.isEmpty()) {
                int removed = targetJdbcTemplate.update("DELETE FROM dsp.kpi_measure");
                log.info("No theme KPIs configured; removed {} kpi_measure row(s)", removed);
                return;
            }
            String placeholders = names.stream().map(name -> "?").reduce((a, b) -> a + ", " + b).orElse("?");
            String sql = "DELETE FROM dsp.kpi_measure WHERE kpi_name NOT IN (" + placeholders + ")";
            int removed = targetJdbcTemplate.update(sql, names.toArray());
            log.info("Removed {} kpi_measure row(s) for themes no longer configured", removed);
        });
    }

    private void refreshTotalizerMaterializedViews() {
        List<String> views = targetJdbcTemplate.query(
                "SELECT matviewname FROM pg_matviews WHERE schemaname = 'dsp' ORDER BY matviewname",
                (rs, rowNum) -> rs.getString(1));
        if (views.isEmpty()) {
            log.info("No materialized views in schema dsp; skipping totalizer refresh");
            return;
        }
        for (String view : views) {
            refreshView(view);
        }
    }

    private void refreshView(String view) {
        String qualified = "dsp." + quote(view);
        if (!hasUniqueIndex(view)) {
            log.warn("Materialized view {} has no unique index; refreshing without CONCURRENTLY", qualified);
            targetJdbcTemplate.execute("REFRESH MATERIALIZED VIEW " + qualified);
            return;
        }
        try {
            targetJdbcTemplate.execute("REFRESH MATERIALIZED VIEW CONCURRENTLY " + qualified);
            log.info("Refreshed materialized view {} concurrently", qualified);
        } catch (DataAccessException ex) {
            log.warn(
                    "Concurrent refresh of {} failed ({}); refreshing without CONCURRENTLY",
                    qualified, ex.getMostSpecificCause().getMessage());
            targetJdbcTemplate.execute("REFRESH MATERIALIZED VIEW " + qualified);
        }
    }

    private boolean hasUniqueIndex(String view) {
        Boolean unique = targetJdbcTemplate.queryForObject("""
                SELECT EXISTS (
                    SELECT 1
                    FROM pg_index i
                    JOIN pg_class t ON t.oid = i.indrelid
                    JOIN pg_namespace n ON n.oid = t.relnamespace
                    WHERE n.nspname = 'dsp'
                      AND t.relname = ?
                      AND i.indisunique
                      AND i.indisvalid
                )
                """, Boolean.class, view);
        return Boolean.TRUE.equals(unique);
    }

    private static BigDecimal toBigDecimal(Object value) {
        if (value == null) {
            return BigDecimal.ZERO;
        }
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        return new BigDecimal(String.valueOf(value));
    }

    private static String quote(String identifier) {
        if (identifier == null || identifier.isBlank()) {
            throw new IllegalArgumentException("SQL identifier must not be blank");
        }
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }
}
