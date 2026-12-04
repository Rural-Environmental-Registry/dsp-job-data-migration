package br.car.dsp_batch.batch.partitioner;

import br.car.dsp_batch.layer.metadata.ColumnMetadata;
import br.car.dsp_batch.layer.metadata.QualifiedTable;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Locale;

/**
 * Reads source primary-key column types from {@code information_schema} and classifies partition strategies.
 */
public final class SourcePrimaryKeyCatalog {

    private SourcePrimaryKeyCatalog() {
    }

    public static String requireSourcePkUdt(JdbcTemplate jdbc, String qualifiedTable, String column) {
        QualifiedTable table = QualifiedTable.parse(qualifiedTable);
        List<String> udts = jdbc.query(
                """
                SELECT udt_name
                FROM information_schema.columns
                WHERE table_schema = ? AND table_name = ? AND column_name = ?
                """,
                (rs, rowNum) -> rs.getString("udt_name"),
                table.schema(),
                table.table(),
                column);
        if (udts.isEmpty() || udts.getFirst() == null || udts.getFirst().isBlank()) {
            throw new IllegalStateException(
                    "Source PK column " + column + " not found on " + qualifiedTable);
        }
        return udts.getFirst();
    }

    public static String primaryKeyUdtFromColumns(List<ColumnMetadata> columns, String primaryKeyColumn) {
        for (ColumnMetadata column : columns) {
            if (primaryKeyColumn.equals(column.name())) {
                return column.udtName();
            }
        }
        throw new IllegalStateException(
                "Primary key column " + primaryKeyColumn + " not found in column metadata");
    }

    /**
     * @return true when the partition column should use integer MIN/MAX range semantics
     */
    public static boolean isIntegerLikePkUdt(String udtName) {
        if (udtName == null || udtName.isBlank()) {
            return false;
        }
        return switch (udtName.toLowerCase(Locale.ROOT).trim()) {
            case "int2", "int4", "int8", "serial", "bigserial", "smallserial" -> true;
            default -> false;
        };
    }
}