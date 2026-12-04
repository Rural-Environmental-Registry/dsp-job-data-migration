package br.car.dsp_batch.batch.reader;

import br.car.dsp_batch.batch.partitioner.ColumnRangePartitioner;
import org.springframework.batch.item.ExecutionContext;

/**
 * Resolves partition keys from a step {@link ExecutionContext} into typed semi-open ranges.
 */
public final class PartitionStepContextSupport {

    private PartitionStepContextSupport() {
    }

    public static SemiOpenPkRange readSemiOpenRange(ExecutionContext stepContext, boolean integerLikePk) {
        return readSemiOpenRange(
                stepContext.get(ColumnRangePartitioner.MIN_ID),
                stepContext.get(ColumnRangePartitioner.MAX_ID),
                integerLikePk);
    }

  /** Reads bounds from {@code @Value("#{stepExecutionContext['minId']}")} style injection (often a {@link Map}). */
    public static SemiOpenPkRange readSemiOpenRange(Object min, Object max, boolean integerLikePk) {
        if (integerLikePk) {
            return SemiOpenPkRange.forIntegerLike(toLong(min), toLong(max));
        }
        return SemiOpenPkRange.forText(toString(min), toString(max));
    }

    private static Long toLong(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        String text = value.toString();
        if (text.isBlank()) {
            return null;
        }
        return Long.parseLong(text);
    }

    private static String toString(Object value) {
        if (value == null) {
            return null;
        }
        String text = value.toString();
        return text.isBlank() ? null : text;
    }
}