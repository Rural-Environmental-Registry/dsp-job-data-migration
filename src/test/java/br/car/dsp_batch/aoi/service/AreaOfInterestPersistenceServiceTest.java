package br.car.dsp_batch.aoi.service;

import br.car.dsp_batch.aoi.config.AreaOfInterestConfig;
import br.car.dsp_batch.aoi.metadata.AreaOfInterestTableMetadata;
import br.car.dsp_batch.aoi.territory.AreaOfInterestTerritoryLevel3Resolver;
import br.car.dsp_batch.kpi.config.KpisProperties;
import br.car.dsp_batch.layer.dto.LayerFeatureRecord;
import br.car.dsp_batch.layer.metadata.ColumnMetadata;
import br.car.dsp_batch.layer.metadata.QualifiedTable;
import br.car.dsp_batch.temporal.TemporalTestFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ParameterizedPreparedStatementSetter;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Types;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AreaOfInterestPersistenceServiceTest {

    private AreaOfInterestTerritoryLevel3Resolver resolver;
    private JdbcTemplate target;
    private JdbcTemplate geoTarget;
    private AreaOfInterestPersistenceService persistenceService;

    @BeforeEach
    void setUp() {
        resolver = mock(AreaOfInterestTerritoryLevel3Resolver.class);
        target = mock(JdbcTemplate.class);
        geoTarget = mock(JdbcTemplate.class);
        KpisProperties kpis = new KpisProperties();
        kpis.setAreaUnitOfMeasurement("ha");
        persistenceService = new AreaOfInterestPersistenceService(target, geoTarget, resolver, kpis);
        when(target.batchUpdate(anyString(), any(), anyInt(), any())).thenReturn(new int[][] {{1}});
        when(geoTarget.batchUpdate(anyString(), any(), anyInt(), any())).thenReturn(new int[][] {{1}});
        when(resolver.resolveChunk(any())).thenReturn(Map.of("aoi-1", "3509502", "aoi-2", "3509502"));
    }

    @Test
    void upsertAll_ResolvesTheChunkOnceAndWritesGeoTargetOnce() {
        LayerFeatureRecord first = item("aoi-1");
        LayerFeatureRecord second = item("aoi-2");

        persistenceService.upsertAll(List.of(first, second), metadataWithoutSourceTerritoryColumn());

        verify(resolver, times(1)).resolveChunk(any());
        assertEquals("3509502", first.getAttribute(AreaOfInterestConfig.TERRITORY_LEVEL_3_ID_COLUMN));
        assertEquals("3509502", second.getAttribute(AreaOfInterestConfig.TERRITORY_LEVEL_3_ID_COLUMN));
        verify(geoTarget, times(1)).batchUpdate(anyString(), any(), anyInt(), any());
        verify(target, times(1)).batchUpdate(
                org.mockito.ArgumentMatchers.contains("COALESCE(?::numeric"),
                any(),
                anyInt(),
                any());
    }

    @Test
    void upsertAll_SkipsResolverWhenSourceValuePresent() {
        LayerFeatureRecord item = item("aoi-1");
        item.putAttribute("territory_level_3_fk", "from-source");

        persistenceService.upsertAll(List.of(item), metadataWithSourceTerritoryColumn());

        verify(resolver, never()).resolveChunk(any());
        verify(geoTarget, times(1)).batchUpdate(anyString(), any(), anyInt(), any());
    }

    @Test
    void upsertAll_FallsBackToResolverWhenSourceValueBlank() {
        LayerFeatureRecord item = item("aoi-1");
        item.putAttribute("territory_level_3_fk", "  ");

        persistenceService.upsertAll(List.of(item), metadataWithSourceTerritoryColumn());

        verify(resolver, times(1)).resolveChunk(any());
        assertEquals("3509502", item.getAttribute(AreaOfInterestConfig.TERRITORY_LEVEL_3_ID_COLUMN));
    }

    @Test
    void upsertAll_KeepsSourceAreaWhenFilled() throws Exception {
        LayerFeatureRecord item = item("aoi-1");
        item.putAttribute("total_area", new BigDecimal("12.5"));
        item.putAttribute("total_area_zero", BigDecimal.ZERO);

        persistenceService.upsertAll(List.of(item), metadataWithSourceArea("total_area"));

        PreparedStatement statement = mock(PreparedStatement.class);
        businessSetter().setValues(statement, item);

        verify(statement).setBigDecimal(4, new BigDecimal("12.5"));
        verify(statement).setBigDecimal(5, new BigDecimal("10000"));
        verify(statement, never()).setNull(eq(4), eq(Types.NUMERIC));
    }

    @Test
    void upsertAll_KeepsZeroFromSource() throws Exception {
        LayerFeatureRecord item = item("aoi-1");
        item.putAttribute("total_area", BigDecimal.ZERO);

        persistenceService.upsertAll(List.of(item), metadataWithSourceArea("total_area"));

        PreparedStatement statement = mock(PreparedStatement.class);
        businessSetter().setValues(statement, item);

        verify(statement).setBigDecimal(4, BigDecimal.ZERO);
    }

    @Test
    void upsertAll_UsesGeometryAreaWhenSourceAreaIsBlank() throws Exception {
        LayerFeatureRecord item = item("aoi-1");
        item.putAttribute("total_area", "  ");

        persistenceService.upsertAll(List.of(item), metadataWithSourceArea("total_area"));

        PreparedStatement statement = mock(PreparedStatement.class);
        businessSetter().setValues(statement, item);

        verify(statement).setNull(4, Types.NUMERIC);
        verify(statement).setBigDecimal(eq(5), eq(new BigDecimal("10000")));
    }

    @Test
    void upsertAll_BusinessSqlCalculatesAreaAndGeoSqlDoesNot() {
        persistenceService.upsertAll(List.of(item("aoi-1")), metadataWithoutSourceTerritoryColumn());

        verify(target).batchUpdate(
                org.mockito.ArgumentMatchers.argThat(sql ->
                        sql.contains("COALESCE(?::numeric")
                                && sql.contains("ST_Area")
                                && sql.contains("area")
                                && sql.contains("EXCLUDED.area")),
                any(),
                anyInt(),
                any());
        verify(geoTarget).batchUpdate(
                org.mockito.ArgumentMatchers.argThat(sql -> !sql.contains("COALESCE")),
                any(),
                anyInt(),
                any());
    }

    @SuppressWarnings("unchecked")
    private ParameterizedPreparedStatementSetter<LayerFeatureRecord> businessSetter() {
        org.mockito.ArgumentCaptor<ParameterizedPreparedStatementSetter<LayerFeatureRecord>> captor =
                org.mockito.ArgumentCaptor.forClass(ParameterizedPreparedStatementSetter.class);
        verify(target).batchUpdate(anyString(), any(), anyInt(), captor.capture());
        return captor.getValue();
    }

    private static LayerFeatureRecord item(String id) {
        LayerFeatureRecord item = new LayerFeatureRecord();
        item.setId(id);
        item.setGeometryEwkb(new byte[] {1, 2, 3});
        item.putAttribute("id", id);
        item.putAttribute("creation_date", java.time.OffsetDateTime.parse("2024-01-01T00:00:00Z"));
        return item;
    }

    private static AreaOfInterestTableMetadata metadataWithoutSourceTerritoryColumn() {
        return metadata(null, null);
    }

    private static AreaOfInterestTableMetadata metadataWithSourceTerritoryColumn() {
        return metadata("territory_level_3_fk", null);
    }

    private static AreaOfInterestTableMetadata metadataWithSourceArea(String totalAreaColumn) {
        return metadata(null, totalAreaColumn);
    }

    private static AreaOfInterestTableMetadata metadata(String territoryColumn, String totalAreaColumn) {
        java.util.List<ColumnMetadata> columns = new java.util.ArrayList<>();
        columns.add(new ColumnMetadata("id", "int8", null, null, null, false, false));
        columns.add(new ColumnMetadata("creation_date", "timestamptz", null, null, null, false, false));
        if (territoryColumn != null) {
            columns.add(new ColumnMetadata(territoryColumn, "int8", null, null, null, false, false));
        }
        if (totalAreaColumn != null) {
            columns.add(new ColumnMetadata(totalAreaColumn, "numeric", null, null, null, false, false));
        }
        columns.add(new ColumnMetadata("geom", "geometry", null, null, null, true, true));
        return new AreaOfInterestTableMetadata(
                "area_of_interest",
                "area-of-interest",
                new QualifiedTable("conservation", "units"),
                new QualifiedTable("dsp", "area_of_interest"),
                "id",
                TemporalTestFixtures.timestamptz("creation_date"),
                null,
                territoryColumn,
                totalAreaColumn,
                "geom",
                4674,
                columns,
                List.of(),
                "1=1"
        );
    }
}
