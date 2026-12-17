package br.car.dsp_batch.batch.partitioner;

import org.junit.jupiter.api.Test;
import org.springframework.batch.item.ExecutionContext;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.RowMapper;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ColumnRangePartitionerTest {

    private static void stubLongPkQueries(JdbcOperations jdbc) {
        doAnswer(invocation -> resolveLongPkQuery(invocation.getArgument(0), invocation.getArguments())).when(jdbc)
                .query(anyString(), any(RowMapper.class), anyLong());
        doAnswer(invocation -> resolveLongPkQuery(invocation.getArgument(0), invocation.getArguments())).when(jdbc)
                .query(anyString(), any(RowMapper.class), anyLong(), anyLong());
    }

    private static List<Long> resolveLongPkQuery(String sql, Object[] allArgs) {
        if (sql.contains(" > ?")) {
            long after = ((Number) allArgs[2]).longValue();
            long offset = ((Number) allArgs[3]).longValue();
            return List.of(after + offset + 1L);
        }
        long offset = ((Number) allArgs[2]).longValue();
        return List.of(1L + offset);
    }

    private static void stubTextPkQueries(JdbcOperations jdbc) {
        doAnswer(invocation -> resolveTextPkQuery(invocation.getArgument(0), invocation.getArguments())).when(jdbc)
                .query(anyString(), any(RowMapper.class), anyLong());
        doAnswer(invocation -> resolveTextPkQuery(invocation.getArgument(0), invocation.getArguments())).when(jdbc)
                .query(anyString(), any(RowMapper.class), anyString(), anyLong());
    }

    private static List<String> resolveTextPkQuery(String sql, Object[] allArgs) {
        if (sql.contains(" > ?")) {
            String after = (String) allArgs[2];
            long offset = ((Number) allArgs[3]).longValue();
            int base = Integer.parseInt(after.substring(after.indexOf('-') + 1));
            return List.of("cut-" + (base + offset + 1));
        }
        long offset = ((Number) allArgs[2]).longValue();
        return List.of("cut-" + offset);
    }

    @Test
    void partition_IntegerExclusive_UsesSemiOpenBounds() {
        JdbcOperations jdbc = mock(JdbcOperations.class);
        when(jdbc.queryForObject(contains("COUNT"), eq(Long.class))).thenReturn(100L);
        stubLongPkQueries(jdbc);

        ColumnRangePartitioner partitioner = new ColumnRangePartitioner(
                jdbc, "src.t", "id", null, "int4", ColumnRangePartitioner.RangeBoundaryStyle.EXCLUSIVE_MAX);

        Map<String, ExecutionContext> partitions = partitioner.partition(4);

        assertFalse(partitions.get("partition0").containsKey(ColumnRangePartitioner.MIN_ID));
        assertEquals(26L, partitions.get("partition0").getLong(ColumnRangePartitioner.MAX_ID));
        assertEquals(26L, partitions.get("partition1").getLong(ColumnRangePartitioner.MIN_ID));
        assertEquals(51L, partitions.get("partition1").getLong(ColumnRangePartitioner.MAX_ID));
        assertEquals(76L, partitions.get("partition3").getLong(ColumnRangePartitioner.MIN_ID));
        assertFalse(partitions.get("partition3").containsKey(ColumnRangePartitioner.MAX_ID));
        verify(jdbc, never()).query(contains("MIN("), any(RowMapper.class), any());
        verify(jdbc).query(contains("id > ?"), any(RowMapper.class), eq(26L), eq(24L));
    }

    @Test
    void partition_IntegerInclusive_KeepsLongBounds() {
        JdbcOperations jdbc = mock(JdbcOperations.class);
        when(jdbc.queryForObject(contains("COUNT"), eq(Long.class))).thenReturn(4L);
        stubLongPkQueries(jdbc);

        ColumnRangePartitioner partitioner = new ColumnRangePartitioner(
                jdbc, "src.t", "id", null, "int8", ColumnRangePartitioner.RangeBoundaryStyle.INCLUSIVE_MAX);

        Map<String, ExecutionContext> partitions = partitioner.partition(2);

        assertEquals(1L, partitions.get("partition0").getLong(ColumnRangePartitioner.MIN_ID));
        assertEquals(2L, partitions.get("partition0").getLong(ColumnRangePartitioner.MAX_ID));
        assertEquals(3L, partitions.get("partition1").getLong(ColumnRangePartitioner.MIN_ID));
        assertEquals(4L, partitions.get("partition1").getLong(ColumnRangePartitioner.MAX_ID));
    }

    @Test
    void partition_TextInclusive_ConstantColumnUsesSingleFullScan() {
        JdbcOperations jdbc = mock(JdbcOperations.class);
        when(jdbc.queryForObject(contains("COUNT"), eq(Long.class))).thenReturn(27L);
        doAnswer(invocation -> {
            String sql = invocation.getArgument(0, String.class);
            if (sql.contains(" > ?")) {
                return List.of();
            }
            return List.of("BR");
        }).when(jdbc).query(anyString(), any(RowMapper.class), anyLong());

        ColumnRangePartitioner partitioner = new ColumnRangePartitioner(
                jdbc, "geo.unidade_federativa", "cd_pais", null, "varchar",
                ColumnRangePartitioner.RangeBoundaryStyle.INCLUSIVE_MAX);

        Map<String, ExecutionContext> partitions = partitioner.partition(12);

        assertEquals(1, partitions.size());
        assertFalse(partitions.get("partition0").containsKey(ColumnRangePartitioner.MIN_ID));
        assertFalse(partitions.get("partition0").containsKey(ColumnRangePartitioner.MAX_ID));
        verify(jdbc, never()).query(contains(" > ?"), any(RowMapper.class), anyString(), anyLong());
    }

    @Test
    void partition_TextInclusive_ReadsRowIndexFromStart() {
        JdbcOperations jdbc = mock(JdbcOperations.class);
        when(jdbc.queryForObject(contains("COUNT"), eq(Long.class))).thenReturn(4L);
        doAnswer(invocation -> {
            String sql = invocation.getArgument(0, String.class);
            if (sql.contains(" > ?")) {
                return List.of();
            }
            long offset = ((Number) invocation.getArguments()[2]).longValue();
            return List.of("uf-" + offset);
        }).when(jdbc).query(anyString(), any(RowMapper.class), anyLong());

        ColumnRangePartitioner partitioner = new ColumnRangePartitioner(
                jdbc, "geo.municipio", "sigla_uf", null, "varchar",
                ColumnRangePartitioner.RangeBoundaryStyle.INCLUSIVE_MAX);

        Map<String, ExecutionContext> partitions = partitioner.partition(2);

        assertEquals("uf-0", partitions.get("partition0").getString(ColumnRangePartitioner.MIN_ID));
        assertEquals("uf-1", partitions.get("partition0").getString(ColumnRangePartitioner.MAX_ID));
        assertEquals("uf-2", partitions.get("partition1").getString(ColumnRangePartitioner.MIN_ID));
        assertEquals("uf-3", partitions.get("partition1").getString(ColumnRangePartitioner.MAX_ID));
        verify(jdbc, never()).query(contains(" > ?"), any(RowMapper.class), anyString(), anyLong());
    }

    @Test
    void partition_TextPk_UsesKeysetChainedCuts() {
        JdbcOperations jdbc = mock(JdbcOperations.class);
        when(jdbc.queryForObject(contains("COUNT"), eq(Long.class))).thenReturn(4L);
        stubTextPkQueries(jdbc);

        ColumnRangePartitioner partitioner = new ColumnRangePartitioner(
                jdbc, "src.t", "pk", null, "text", ColumnRangePartitioner.RangeBoundaryStyle.EXCLUSIVE_MAX);

        Map<String, ExecutionContext> partitions = partitioner.partition(4);

        assertEquals("cut-1", partitions.get("partition0").getString(ColumnRangePartitioner.MAX_ID));
        assertFalse(partitions.get("partition0").containsKey(ColumnRangePartitioner.MIN_ID));
        assertEquals("cut-1", partitions.get("partition1").getString(ColumnRangePartitioner.MIN_ID));
        assertEquals("cut-2", partitions.get("partition1").getString(ColumnRangePartitioner.MAX_ID));
        assertEquals("cut-3", partitions.get("partition3").getString(ColumnRangePartitioner.MIN_ID));
        assertFalse(partitions.get("partition3").containsKey(ColumnRangePartitioner.MAX_ID));
        verify(jdbc).query(contains("pk > ?"), any(RowMapper.class), eq("cut-1"), eq(0L));
    }

    @Test
    void partition_TextSingleWorker_SkipsBoundaryQueries() {
        JdbcOperations jdbc = mock(JdbcOperations.class);
        ColumnRangePartitioner partitioner = new ColumnRangePartitioner(
                jdbc, "src.t", "pk", null, "varchar", ColumnRangePartitioner.RangeBoundaryStyle.EXCLUSIVE_MAX);

        Map<String, ExecutionContext> partitions = partitioner.partition(1);

        assertEquals(1, partitions.size());
        assertFalse(partitions.get("partition0").containsKey(ColumnRangePartitioner.MIN_ID));
        verify(jdbc, never()).queryForObject(anyString(), eq(Long.class));
    }
}