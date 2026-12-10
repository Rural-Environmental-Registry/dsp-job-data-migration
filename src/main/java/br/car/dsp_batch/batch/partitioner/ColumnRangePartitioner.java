package br.car.dsp_batch.batch.partitioner;

import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.core.partition.support.Partitioner;
import org.springframework.batch.item.ExecutionContext;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Partitions a table by primary-key ranges for parallel workers.
 * <p>
 * Exclusive cuts (AOI and layers, unique keys) walk forward with
 * {@code WHERE pk > ? ORDER BY pk LIMIT 1 OFFSET ?}.
 * Inclusive cuts (admin jobs) read the value at each row index with {@code OFFSET} from the
 * start. The partition column there is often a repeated parent key, so {@code pk > previous}
 * would skip the rest of that value and miss the target row.
 * A column with a single distinct value becomes one full scan: every range would be the same
 * and every worker would read the whole table.
 * {@link RangeBoundaryStyle} controls whether {@code maxId} in the execution context is inclusive
 * (admin jobs) or an exclusive upper bound (AOI and layers).
 */
@Slf4j
public class ColumnRangePartitioner implements Partitioner {

    public static final String MIN_ID = "minId";
    public static final String MAX_ID = "maxId";

    public enum RangeBoundaryStyle {
        /** {@code pk >= minId AND pk <= maxId} — administrative unit jobs. */
        INCLUSIVE_MAX,
        /** {@code pk >= minId AND pk < maxId} when both ends are present. */
        EXCLUSIVE_MAX
    }

    private final JdbcOperations jdbcTemplate;
    private final String table;
    private final String column;
    private final String whereClause;
    private final String primaryKeyUdtName;
    private final RangeBoundaryStyle boundaryStyle;

    public ColumnRangePartitioner(DataSource dataSource,
                                  String table,
                                  String column,
                                  String whereClause,
                                  String primaryKeyUdtName,
                                  RangeBoundaryStyle boundaryStyle) {
        this(new JdbcTemplate(dataSource), table, column, whereClause, primaryKeyUdtName, boundaryStyle);
    }

    ColumnRangePartitioner(JdbcOperations jdbcTemplate,
                           String table,
                           String column,
                           String whereClause,
                           String primaryKeyUdtName,
                           RangeBoundaryStyle boundaryStyle) {
        this.jdbcTemplate = jdbcTemplate;
        this.table = table;
        this.column = column;
        this.whereClause = whereClause;
        this.primaryKeyUdtName = primaryKeyUdtName;
        this.boundaryStyle = boundaryStyle;
    }

    @Override
    public Map<String, ExecutionContext> partition(int gridSize) {
        int size = Math.max(1, gridSize);
        log.debug("Starting PK partitioning: table={}, column={}, udt={}, style={}, gridSize={}, where={}",
                table, column, primaryKeyUdtName, boundaryStyle, size, whereClause);
        if (SourcePrimaryKeyCatalog.isIntegerLikePkUdt(primaryKeyUdtName)) {
            log.debug("PK {} classified as integer-like; using keyset-chained volume cuts", column);
            return partitionIntegerLike(size);
        }
        log.debug("PK {} classified as text-like; using keyset-chained volume cuts", column);
        return partitionTextLike(size);
    }

    private Map<String, ExecutionContext> partitionIntegerLike(int gridSize) {
        if (gridSize == 1) {
            return singlePartitionWithoutRange();
        }

        long count = countRows();
        if (count == 0) {
            return singlePartitionWithoutRange();
        }
        if (count == 1) {
            LongKeyIndexWalker walker = new LongKeyIndexWalker();
            long only = walker.pkAtRowIndex(0);
            return singleRangePartition(only, only);
        }

        log.info("Partitioning column '{}' (udt={}) with {} rows into {} partitions.",
                column, primaryKeyUdtName, count, gridSize);

        if (boundaryStyle == RangeBoundaryStyle.EXCLUSIVE_MAX) {
            return buildExclusiveVolumePartitionsLong(count, gridSize);
        }
        return buildInclusiveVolumePartitionsLong(count, gridSize);
    }

    private Map<String, ExecutionContext> buildInclusiveVolumePartitionsLong(long count, int gridSize) {
        LongKeyIndexWalker walker = new LongKeyIndexWalker();
        long first = walker.pkAtRowIndexFromStart(0);
        long last = walker.pkAtRowIndexFromStart(count - 1);
        if (first == last) {
            log.info("Partition column '{}' is constant ({}); using a single full scan.", column, first);
            return singlePartitionWithoutRange();
        }

        Map<String, ExecutionContext> result = new HashMap<>();
        for (int i = 0; i < gridSize; i++) {
            long startOffset = i * count / gridSize;
            long endOffset = (i + 1L) * count / gridSize - 1;
            if (startOffset > endOffset) {
                continue;
            }

            // Territorial jobs partition on columns such as parent_id (non-unique). Each cut must
            // address the N-th row, not the next distinct value after the previous boundary.
            long min = walker.pkAtRowIndexFromStart(startOffset);
            long max = walker.pkAtRowIndexFromStart(endOffset);
            ExecutionContext value = new ExecutionContext();
            value.putLong(MIN_ID, min);
            value.putLong(MAX_ID, max);
            result.put("partition" + i, value);
            log.info("Created partition {}: minId={}, maxId={}", i, min, max);
        }
        return result;
    }

    private Map<String, ExecutionContext> buildExclusiveVolumePartitionsLong(long count, int gridSize) {
        List<Long> cuts = volumeCutPrimaryKeysLong(count, gridSize);
        Map<String, ExecutionContext> result = new HashMap<>();

        for (int i = 0; i < gridSize; i++) {
            ExecutionContext ctx = new ExecutionContext();
            if (i > 0) {
                ctx.putLong(MIN_ID, cuts.get(i - 1));
            }
            if (i < gridSize - 1) {
                ctx.putLong(MAX_ID, cuts.get(i));
            }
            result.put("partition" + i, ctx);
            log.info("Created integer partition {}: minId={}, maxId={} (exclusive)",
                    i, ctx.get(MIN_ID), ctx.get(MAX_ID));
        }
        return result;
    }

    private Map<String, ExecutionContext> partitionTextLike(int gridSize) {
        if (gridSize == 1) {
            return singlePartitionWithoutRange();
        }

        long count = countRows();
        if (count == 0) {
            return singlePartitionWithoutRange();
        }
        if (boundaryStyle == RangeBoundaryStyle.INCLUSIVE_MAX) {
            return buildInclusiveVolumePartitionsText(count, gridSize);
        }

        List<String> cuts = volumeCutPrimaryKeysText(count, gridSize);

        Map<String, ExecutionContext> result = new HashMap<>();
        for (int i = 0; i < gridSize; i++) {
            ExecutionContext ctx = new ExecutionContext();
            if (i > 0) {
                ctx.putString(MIN_ID, cuts.get(i - 1));
            }
            if (i < gridSize - 1) {
                ctx.putString(MAX_ID, cuts.get(i));
            }
            result.put("partition" + i, ctx);
            log.info("Created text partition {}: minId={}, maxId={} (exclusive)",
                    i, ctx.get(MIN_ID), ctx.get(MAX_ID));
        }
        return result;
    }

    private Map<String, ExecutionContext> buildInclusiveVolumePartitionsText(long count, int gridSize) {
        TextKeyIndexWalker walker = new TextKeyIndexWalker();
        String first = walker.pkAtRowIndexFromStart(0);
        String last = walker.pkAtRowIndexFromStart(count - 1);
        if (first.equals(last)) {
            log.info("Partition column '{}' is constant ({}); using a single full scan.", column, first);
            return singlePartitionWithoutRange();
        }

        log.info("Partitioning column '{}' (udt={}) with {} rows into {} partitions.",
                column, primaryKeyUdtName, count, gridSize);

        Map<String, ExecutionContext> result = new HashMap<>();
        for (int i = 0; i < gridSize; i++) {
            long startOffset = i * count / gridSize;
            long endOffset = (i + 1L) * count / gridSize - 1;
            if (startOffset > endOffset) {
                continue;
            }

            String min = walker.pkAtRowIndexFromStart(startOffset);
            String max = walker.pkAtRowIndexFromStart(endOffset);
            ExecutionContext value = new ExecutionContext();
            value.putString(MIN_ID, min);
            value.putString(MAX_ID, max);
            result.put("partition" + i, value);
            log.info("Created partition {}: minId={}, maxId={}", i, min, max);
        }
        return result;
    }

    private List<Long> volumeCutPrimaryKeysLong(long count, int gridSize) {
        LongKeyIndexWalker walker = new LongKeyIndexWalker();
        List<Long> cuts = new ArrayList<>();
        for (int i = 1; i < gridSize; i++) {
            cuts.add(walker.pkAtRowIndex(count * i / gridSize));
        }
        return cuts;
    }

    private List<String> volumeCutPrimaryKeysText(long count, int gridSize) {
        TextKeyIndexWalker walker = new TextKeyIndexWalker();
        List<String> cuts = new ArrayList<>();
        for (int i = 1; i < gridSize; i++) {
            cuts.add(walker.pkAtRowIndex(count * i / gridSize));
        }
        return cuts;
    }

    private long countRows() {
        String sql = "SELECT COUNT(*) FROM " + table;
        if (hasWhereClause()) {
            sql += " WHERE " + whereClause;
        }
        Long count = jdbcTemplate.queryForObject(sql, Long.class);
        log.debug("Partition row count: table={}, column={}, count={}", table, column, count);
        return count == null ? 0L : count;
    }

    private IllegalStateException missingPkAtRowIndex(long rowIndex) {
        return new IllegalStateException(
                "Missing PK at row index " + rowIndex + " on " + table + " column " + column);
    }

    /**
     * Locates the PK at the {@code rowIndex}-th row (0-based) in {@code ORDER BY column},
     * advancing forward only via keyset continuation from the last resolved row.
     */
    private final class LongKeyIndexWalker {

        private long currentRowIndex = -1;
        private Long lastPk;

        long pkAtRowIndex(long targetIndex) {
            if (targetIndex < currentRowIndex) {
                throw new IllegalStateException(
                        "Partition key walk regressed on " + table + ": " + targetIndex + " < " + currentRowIndex);
            }
            if (targetIndex == currentRowIndex) {
                if (lastPk == null) {
                    throw missingPkAtRowIndex(targetIndex);
                }
                return lastPk;
            }
            lastPk = queryLongAtIndex(lastPk, currentRowIndex, targetIndex);
            currentRowIndex = targetIndex;
            return lastPk;
        }

        long pkAtRowIndexFromStart(long targetIndex) {
            return queryLongFromStart(targetIndex);
        }

        private Long queryLongAtIndex(Long afterPk, long fromIndex, long targetIndex) {
            if (fromIndex < 0) {
                return queryLongFromStart(targetIndex);
            }
            long steps = targetIndex - fromIndex;
            return queryLongAfter(afterPk, steps);
        }

        private Long queryLongFromStart(long targetIndex) {
            String sql = "SELECT " + column + " FROM " + table;
            if (hasWhereClause()) {
                sql += " WHERE " + whereClause;
            }
            sql += " ORDER BY " + column + " LIMIT 1 OFFSET ?";
            List<Long> found = jdbcTemplate.query(sql, (rs, rowNum) -> rs.getLong(1), targetIndex);
            return requireLong(found, targetIndex);
        }

        private Long queryLongAfter(long afterPk, long steps) {
            if (steps <= 0) {
                throw missingPkAtRowIndex(currentRowIndex + steps);
            }
            String sql = "SELECT " + column + " FROM " + table + " WHERE ";
            if (hasWhereClause()) {
                sql += "(" + whereClause + ") AND ";
            }
            sql += column + " > ? ORDER BY " + column + " LIMIT 1 OFFSET ?";
            long bindOffset = steps - 1;
            List<Long> found = jdbcTemplate.query(sql, (rs, rowNum) -> rs.getLong(1), afterPk, bindOffset);
            return requireLong(found, currentRowIndex + steps);
        }

        private Long requireLong(List<Long> found, long rowIndex) {
            if (found.isEmpty()) {
                throw missingPkAtRowIndex(rowIndex);
            }
            Long value = found.getFirst();
            if (value == null) {
                throw missingPkAtRowIndex(rowIndex);
            }
            return value;
        }
    }

    private final class TextKeyIndexWalker {

        private long currentRowIndex = -1;
        private String lastPk;

        String pkAtRowIndex(long targetIndex) {
            if (targetIndex < currentRowIndex) {
                throw new IllegalStateException(
                        "Partition key walk regressed on " + table + ": " + targetIndex + " < " + currentRowIndex);
            }
            if (targetIndex == currentRowIndex) {
                if (lastPk == null) {
                    throw missingPkAtRowIndex(targetIndex);
                }
                return lastPk;
            }
            lastPk = queryTextAtIndex(lastPk, currentRowIndex, targetIndex);
            currentRowIndex = targetIndex;
            return lastPk;
        }

        String pkAtRowIndexFromStart(long targetIndex) {
            return queryTextFromStart(targetIndex);
        }

        private String queryTextAtIndex(String afterPk, long fromIndex, long targetIndex) {
            if (fromIndex < 0) {
                return queryTextFromStart(targetIndex);
            }
            long steps = targetIndex - fromIndex;
            return queryTextAfter(afterPk, steps);
        }

        private String queryTextFromStart(long targetIndex) {
            String sql = "SELECT " + column + " FROM " + table;
            if (hasWhereClause()) {
                sql += " WHERE " + whereClause;
            }
            sql += " ORDER BY " + column + " LIMIT 1 OFFSET ?";
            List<String> found = jdbcTemplate.query(sql, (rs, rowNum) -> rs.getString(1), targetIndex);
            return requireText(found, targetIndex);
        }

        private String queryTextAfter(String afterPk, long steps) {
            if (steps <= 0) {
                throw missingPkAtRowIndex(currentRowIndex + steps);
            }
            String sql = "SELECT " + column + " FROM " + table + " WHERE ";
            if (hasWhereClause()) {
                sql += "(" + whereClause + ") AND ";
            }
            sql += column + " > ? ORDER BY " + column + " LIMIT 1 OFFSET ?";
            long bindOffset = steps - 1;
            List<String> found = jdbcTemplate.query(sql, (rs, rowNum) -> rs.getString(1), afterPk, bindOffset);
            return requireText(found, currentRowIndex + steps);
        }

        private String requireText(List<String> found, long rowIndex) {
            if (found.isEmpty()) {
                throw missingPkAtRowIndex(rowIndex);
            }
            String value = found.getFirst();
            if (value == null || value.isBlank()) {
                throw missingPkAtRowIndex(rowIndex);
            }
            return value;
        }
    }

    private Map<String, ExecutionContext> singleRangePartition(long min, long max) {
        Map<String, ExecutionContext> result = new HashMap<>();
        ExecutionContext value = new ExecutionContext();
        if (boundaryStyle == RangeBoundaryStyle.INCLUSIVE_MAX) {
            value.putLong(MIN_ID, min);
            value.putLong(MAX_ID, max);
        } else {
            value.putLong(MIN_ID, min);
            value.putLong(MAX_ID, max + 1);
        }
        result.put("partition0", value);
        return result;
    }

    private Map<String, ExecutionContext> singlePartitionWithoutRange() {
        Map<String, ExecutionContext> result = new HashMap<>();
        result.put("partition0", new ExecutionContext());
        return result;
    }

    private boolean hasWhereClause() {
        return whereClause != null && !whereClause.trim().isEmpty();
    }
}