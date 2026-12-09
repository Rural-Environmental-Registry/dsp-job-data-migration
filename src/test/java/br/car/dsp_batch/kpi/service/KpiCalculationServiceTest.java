package br.car.dsp_batch.kpi.service;

import br.car.dsp_batch.kpi.config.ThemeKpiConfig;
import br.car.dsp_batch.kpi.ddl.KpiMeasureTableDdlBuilder;
import br.car.dsp_batch.layer.introspection.SchemaIntrospectionService;
import br.car.dsp_batch.layer.metadata.QualifiedTable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KpiCalculationServiceTest {

    private JdbcTemplate target;
    private JdbcTemplate geoTarget;
    private SchemaIntrospectionService schemaIntrospectionService;
    private KpiCalculationService service;

    @BeforeEach
    void setUp() {
        target = mock(JdbcTemplate.class);
        geoTarget = mock(JdbcTemplate.class);
        schemaIntrospectionService = mock(SchemaIntrospectionService.class);
        PlatformTransactionManager targetTransactionManager = transactionManager();
        PlatformTransactionManager geoTransactionManager = transactionManager();
        service = new KpiCalculationService(
                target,
                geoTarget,
                targetTransactionManager,
                geoTransactionManager,
                schemaIntrospectionService,
                new KpiMeasureTableDdlBuilder());
        when(target.query(startsWith("SELECT matviewname"), any(RowMapper.class))).thenReturn(List.of());
    }

    @Test
    void calculateAndPersist_DeletesEveryMeasureWhenNoThemes() {
        service.calculateAndPersist(List.of());

        verify(target).update("DELETE FROM dsp.kpi_measure");
        verify(target, never()).execute(contains("TRUNCATE"));
        verify(target, never()).update(contains("UPDATE dsp.area_of_interest"), any(Object[].class));
        verify(geoTarget, never()).query(any(PreparedStatementCreator.class), any(ResultSetExtractor.class));
        verify(geoTarget, never()).queryForList(anyString());
    }

    @Test
    void calculateAndPersist_StreamsEachThemeAndDropsThemesLeftBehind() throws Exception {
        when(schemaIntrospectionService.tableExists(eq(geoTarget), any(QualifiedTable.class))).thenReturn(true);
        when(geoTarget.query(any(PreparedStatementCreator.class), any(ResultSetExtractor.class))).thenReturn(0);

        service.calculateAndPersist(List.of(theme("rivers", "ha")));

        org.mockito.ArgumentCaptor<PreparedStatementCreator> creator =
                org.mockito.ArgumentCaptor.forClass(PreparedStatementCreator.class);
        verify(geoTarget).query(creator.capture(), any(ResultSetExtractor.class));

        Connection connection = mock(Connection.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        creator.getValue().createPreparedStatement(connection);

        org.mockito.ArgumentCaptor<String> selectSql = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(connection).prepareStatement(selectSql.capture());
        assertTrue(selectSql.getValue().contains("GROUP BY"));
        assertTrue(selectSql.getValue().contains("dsp.rivers"));
        assertFalse(selectSql.getValue().contains("TRUNCATE"));
        verify(statement).setFetchSize(KpiCalculationService.THEME_FETCH_SIZE);

        verify(target).update("DELETE FROM dsp.kpi_measure WHERE kpi_name = ?", "rivers");
        verify(target).update("DELETE FROM dsp.kpi_measure WHERE kpi_name NOT IN (?)", "rivers");
        verify(target, never()).execute(contains("TRUNCATE"));
        verify(target, never()).execute(contains("UPDATE dsp.area_of_interest"));
        verify(geoTarget, never()).queryForList(anyString());
    }

    @Test
    void calculateAndPersist_RefreshesMaterializedViewConcurrentlyWhenUniqueIndexExists() {
        when(target.query(startsWith("SELECT matviewname"), any(RowMapper.class)))
                .thenReturn(List.of("mv_totalizer"));
        when(target.queryForObject(anyString(), eq(Boolean.class), eq("mv_totalizer"))).thenReturn(true);

        service.calculateAndPersist(List.of());

        verify(target).execute("REFRESH MATERIALIZED VIEW CONCURRENTLY dsp.\"mv_totalizer\"");
    }

    @Test
    void calculateAndPersist_RefreshesWithoutConcurrentlyWhenUniqueIndexIsMissing() {
        when(target.query(startsWith("SELECT matviewname"), any(RowMapper.class)))
                .thenReturn(List.of("mv_totalizer"));
        when(target.queryForObject(anyString(), eq(Boolean.class), eq("mv_totalizer"))).thenReturn(false);

        service.calculateAndPersist(List.of());

        verify(target).execute("REFRESH MATERIALIZED VIEW dsp.\"mv_totalizer\"");
        verify(target, never()).execute(contains("CONCURRENTLY"));
    }

    @Test
    void calculateAndPersist_FallsBackWhenConcurrentRefreshFails() {
        when(target.query(startsWith("SELECT matviewname"), any(RowMapper.class)))
                .thenReturn(List.of("mv_totalizer"));
        when(target.queryForObject(anyString(), eq(Boolean.class), eq("mv_totalizer"))).thenReturn(true);
        doThrow(new DataAccessException("not populated") {
        }).when(target).execute("REFRESH MATERIALIZED VIEW CONCURRENTLY dsp.\"mv_totalizer\"");

        service.calculateAndPersist(List.of());

        verify(target).execute("REFRESH MATERIALIZED VIEW dsp.\"mv_totalizer\"");
    }

    @Test
    void calculateAndPersist_FailsWhenThemeLayerIsMissing() {
        when(schemaIntrospectionService.tableExists(eq(geoTarget), any(QualifiedTable.class))).thenReturn(false);

        assertThrows(IllegalStateException.class,
                () -> service.calculateAndPersist(List.of(theme("rivers", "ha"))));

        verify(target, never()).update(eq("DELETE FROM dsp.kpi_measure WHERE kpi_name = ?"), any(Object.class));
    }

    private static ThemeKpiConfig theme(String layerName, String unit) {
        ThemeKpiConfig theme = new ThemeKpiConfig();
        theme.setLayerName(layerName);
        theme.setUnitOfMeasurement(unit);
        theme.setSlot(1);
        return theme;
    }

    private static PlatformTransactionManager transactionManager() {
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        return manager;
    }
}
