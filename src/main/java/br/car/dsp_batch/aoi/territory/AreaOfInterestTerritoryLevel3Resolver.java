package br.car.dsp_batch.aoi.territory;

import br.car.dsp_batch.layer.dto.LayerFeatureRecord;
import br.car.dsp_batch.layer.introspection.SchemaIntrospectionService;
import br.car.dsp_batch.layer.metadata.QualifiedTable;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Resolves {@code territory_level_3_id} for a chunk of AOI geometries already in memory.
 * One query per chunk. The level-3 GIST index filters candidates; intersection area runs
 * only when an AOI touches more than one municipality.
 */
@Slf4j
@Service
public class AreaOfInterestTerritoryLevel3Resolver {

    static final QualifiedTable LEVEL_3_TABLE = new QualifiedTable("dsp", "territory_level_3");

    private static final String LEVEL_3_SRID_SQL = """
            SELECT public.ST_SRID(geom)
            FROM dsp.territory_level_3
            WHERE geom IS NOT NULL
            LIMIT 1
            """;

    private final JdbcTemplate geoTargetJdbcTemplate;
    private final SchemaIntrospectionService schemaIntrospectionService;
    private volatile Integer cachedLevel3Srid;

    public AreaOfInterestTerritoryLevel3Resolver(
            @Qualifier("geoTargetJdbcTemplate") JdbcTemplate geoTargetJdbcTemplate,
            SchemaIntrospectionService schemaIntrospectionService) {
        this.geoTargetJdbcTemplate = geoTargetJdbcTemplate;
        this.schemaIntrospectionService = schemaIntrospectionService;
    }

    /**
     * @param items AOIs that still need a municipality (source value missing). EWKB is already loaded.
     * @return AOI id to level-3 id. Ids with no candidate are absent.
     */
    public Map<String, String> resolveChunk(List<LayerFeatureRecord> items) {
        List<LayerFeatureRecord> pending = pendingItems(items);
        if (pending.isEmpty()) {
            return Map.of();
        }
        requireLevel3Table();
        int level3Srid = level3Srid();
        log.info("Resolving territory_level_3_id for {} AOI record(s) in one query", pending.size());

        String[] ids = new String[pending.size()];
        byte[][] ewkb = new byte[pending.size()][];
        for (int i = 0; i < pending.size(); i++) {
            LayerFeatureRecord item = pending.get(i);
            ids[i] = String.valueOf(item.getId());
            ewkb[i] = item.getGeometryEwkb();
        }

        try {
            return geoTargetJdbcTemplate.execute((ConnectionCallback<Map<String, String>>) connection ->
                    queryChunk(connection, ids, ewkb, level3Srid));
        } catch (DataAccessException ex) {
            throw new IllegalStateException(
                    "Failed to resolve territory_level_3_id from geometry: " + ex.getMessage(),
                    ex);
        }
    }

    static String chunkResolutionSql() {
        return """
                WITH input AS (
                    SELECT t.id,
                           public.ST_GeomFromEWKB(t.ewkb) AS geom
                    FROM unnest(?::varchar[], ?::bytea[]) AS t(id, ewkb)
                ),
                aoi AS (
                    SELECT id,
                           geom AS geom_aoi,
                           public.ST_Transform(geom, ?) AS geom_l3
                    FROM input
                    WHERE geom IS NOT NULL
                ),
                candidates AS (
                    SELECT a.id AS aoi_id,
                           l3.id AS territory_level_3_id,
                           a.geom_aoi,
                           l3.geom AS l3_geom
                    FROM aoi a
                    JOIN dsp.territory_level_3 l3
                      ON l3.geom && a.geom_l3
                     AND public.ST_Intersects(l3.geom, a.geom_l3)
                ),
                counted AS (
                    SELECT aoi_id, COUNT(*) AS candidate_count
                    FROM candidates
                    GROUP BY aoi_id
                ),
                single AS (
                    SELECT c.aoi_id, c.territory_level_3_id
                    FROM candidates c
                    JOIN counted n ON n.aoi_id = c.aoi_id
                    WHERE n.candidate_count = 1
                ),
                border_ranked AS (
                    SELECT c.aoi_id,
                           c.territory_level_3_id,
                           public.ST_Area(
                               public.ST_Intersection(
                                   c.geom_aoi,
                                   public.ST_Transform(c.l3_geom, public.ST_SRID(c.geom_aoi))
                               )
                           ) AS inter_area
                    FROM candidates c
                    JOIN counted n ON n.aoi_id = c.aoi_id
                    WHERE n.candidate_count > 1
                ),
                border_winner AS (
                    SELECT DISTINCT ON (aoi_id) aoi_id, territory_level_3_id
                    FROM border_ranked
                    ORDER BY aoi_id, inter_area DESC NULLS LAST, territory_level_3_id ASC
                )
                SELECT aoi_id, territory_level_3_id FROM single
                UNION ALL
                SELECT aoi_id, territory_level_3_id FROM border_winner
                """;
    }

    private Map<String, String> queryChunk(Connection connection, String[] ids, byte[][] ewkb, int level3Srid)
            throws java.sql.SQLException {
        Array idArray = null;
        Array ewkbArray = null;
        try {
            idArray = connection.createArrayOf("varchar", ids);
            ewkbArray = connection.createArrayOf("bytea", ewkb);
            try (PreparedStatement statement = connection.prepareStatement(chunkResolutionSql())) {
                statement.setArray(1, idArray);
                statement.setArray(2, ewkbArray);
                statement.setInt(3, level3Srid);
                try (ResultSet rows = statement.executeQuery()) {
                    Map<String, String> resolved = new LinkedHashMap<>();
                    while (rows.next()) {
                        resolved.put(rows.getString("aoi_id"), rows.getString("territory_level_3_id"));
                    }
                    return resolved;
                }
            }
        } finally {
            if (idArray != null) {
                idArray.free();
            }
            if (ewkbArray != null) {
                ewkbArray.free();
            }
        }
    }

    private List<LayerFeatureRecord> pendingItems(List<LayerFeatureRecord> items) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        List<LayerFeatureRecord> pending = new ArrayList<>();
        for (LayerFeatureRecord item : items) {
            if (item.getId() == null || String.valueOf(item.getId()).isBlank()) {
                continue;
            }
            byte[] geometry = item.getGeometryEwkb();
            if (geometry == null || geometry.length == 0) {
                continue;
            }
            pending.add(item);
        }
        return pending;
    }

    private void requireLevel3Table() {
        if (!schemaIntrospectionService.tableExists(geoTargetJdbcTemplate, LEVEL_3_TABLE)) {
            throw new IllegalStateException(
                    "Geo-target table " + LEVEL_3_TABLE.qualified()
                            + " not found. Run admin-unit level-3 migration before AOI.");
        }
    }

    private int level3Srid() {
        Integer cached = cachedLevel3Srid;
        if (cached != null) {
            return cached;
        }
        Integer srid = geoTargetJdbcTemplate.query(LEVEL_3_SRID_SQL, rs -> rs.next() ? rs.getInt(1) : null);
        if (srid == null || srid <= 0) {
            throw new IllegalStateException(
                    "Geo-target table dsp.territory_level_3 has no geometry SRID. "
                            + "Load level-3 polygons before resolving AOI municipalities.");
        }
        cachedLevel3Srid = srid;
        return srid;
    }
}
