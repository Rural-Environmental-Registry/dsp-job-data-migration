package br.car.dsp_batch.aoi.territory;

import br.car.dsp_batch.layer.dto.LayerFeatureRecord;
import br.car.dsp_batch.layer.introspection.SchemaIntrospectionService;
import br.car.dsp_batch.layer.metadata.QualifiedTable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AreaOfInterestTerritoryLevel3ResolverTest {

    private JdbcTemplate geoTargetJdbc;
    private SchemaIntrospectionService schemaIntrospectionService;
    private AreaOfInterestTerritoryLevel3Resolver resolver;

    @BeforeEach
    void setUp() {
        geoTargetJdbc = mock(JdbcTemplate.class);
        schemaIntrospectionService = mock(SchemaIntrospectionService.class);
        resolver = new AreaOfInterestTerritoryLevel3Resolver(geoTargetJdbc, schemaIntrospectionService);
    }

    @Test
    void chunkResolutionSql_FiltersWithLevel3GistAndDefersAreaToBorders() {
        String sql = AreaOfInterestTerritoryLevel3Resolver.chunkResolutionSql();

        assertTrue(sql.contains("unnest(?::varchar[], ?::bytea[])"));
        assertTrue(sql.contains("public.ST_Transform(geom, ?)"));
        assertTrue(sql.contains("l3.geom && a.geom_l3"));
        assertTrue(sql.contains("public.ST_Intersects(l3.geom, a.geom_l3)"));
        assertTrue(sql.contains("n.candidate_count = 1"));
        assertTrue(sql.contains("n.candidate_count > 1"));
        assertTrue(sql.contains("public.ST_Intersection"));
        assertTrue(sql.contains("public.ST_Transform(c.l3_geom, public.ST_SRID(c.geom_aoi))"));
        assertTrue(sql.contains("territory_level_3_id ASC"));
        assertFalse(sql.contains("ST_MakeValid"));
        assertFalse(sql.contains("area_of_interest"));
        assertFalse(sql.contains("ST_Transform(l3.geom"));
    }

    @Test
    void resolveChunk_ReturnsEmptyWithoutQueryWhenNothingToResolve() {
        LayerFeatureRecord blankGeometry = new LayerFeatureRecord();
        blankGeometry.setId("aoi-1");

        assertTrue(resolver.resolveChunk(null).isEmpty());
        assertTrue(resolver.resolveChunk(List.of()).isEmpty());
        assertTrue(resolver.resolveChunk(List.of(blankGeometry)).isEmpty());

        verify(geoTargetJdbc, never()).execute(any(ConnectionCallback.class));
        verify(schemaIntrospectionService, never()).tableExists(any(), any());
    }

    @Test
    void resolveChunk_RunsOneQueryForTheChunk() {
        when(schemaIntrospectionService.tableExists(eq(geoTargetJdbc), eq(AreaOfInterestTerritoryLevel3Resolver.LEVEL_3_TABLE)))
                .thenReturn(true);
        when(geoTargetJdbc.query(anyString(), any(ResultSetExtractor.class))).thenReturn(4326);
        when(geoTargetJdbc.execute(any(ConnectionCallback.class))).thenReturn(Map.of("aoi-1", "l3-b", "aoi-2", "l3-a"));

        Map<String, String> result = resolver.resolveChunk(List.of(item("aoi-1"), item("aoi-2")));

        assertEquals("l3-b", result.get("aoi-1"));
        assertEquals("l3-a", result.get("aoi-2"));
        verify(geoTargetJdbc, times(1)).execute(any(ConnectionCallback.class));
        verify(geoTargetJdbc, times(1)).query(anyString(), any(ResultSetExtractor.class));
    }

    @Test
    void resolveChunk_ReadsLevel3SridOnce() {
        when(schemaIntrospectionService.tableExists(eq(geoTargetJdbc), any(QualifiedTable.class))).thenReturn(true);
        when(geoTargetJdbc.query(anyString(), any(ResultSetExtractor.class))).thenReturn(4674);
        when(geoTargetJdbc.execute(any(ConnectionCallback.class))).thenReturn(Map.of("aoi-1", "l3-b"));

        resolver.resolveChunk(List.of(item("aoi-1")));
        resolver.resolveChunk(List.of(item("aoi-1")));

        verify(geoTargetJdbc, times(1)).query(anyString(), any(ResultSetExtractor.class));
        verify(geoTargetJdbc, times(2)).execute(any(ConnectionCallback.class));
    }

    @Test
    void resolveChunk_FailsWhenLevel3TableIsMissing() {
        when(schemaIntrospectionService.tableExists(eq(geoTargetJdbc), any(QualifiedTable.class))).thenReturn(false);

        IllegalStateException ex = assertThrows(
                IllegalStateException.class,
                () -> resolver.resolveChunk(List.of(item("aoi-1"))));

        assertTrue(ex.getMessage().contains("dsp.territory_level_3"));
        verify(geoTargetJdbc, never()).execute(any(ConnectionCallback.class));
    }

    private static LayerFeatureRecord item(String id) {
        LayerFeatureRecord item = new LayerFeatureRecord();
        item.setId(id);
        item.setGeometryEwkb(new byte[] {1, 2, 3});
        return item;
    }
}
