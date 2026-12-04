package br.car.dsp_batch.batch.reader;

import br.car.dsp_batch.batch.partitioner.ColumnRangePartitioner;
import org.junit.jupiter.api.Test;
import org.springframework.batch.item.ExecutionContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class PartitionStepContextSupportTest {

    @Test
    void readSemiOpenRange_IntegerLike_ReadsLongBounds() {
        ExecutionContext ctx = new ExecutionContext();
        ctx.putLong(ColumnRangePartitioner.MIN_ID, 10L);
        ctx.putLong(ColumnRangePartitioner.MAX_ID, 20L);

        SemiOpenPkRange range = PartitionStepContextSupport.readSemiOpenRange(ctx, true);

        assertEquals(10L, range.minId());
        assertEquals(20L, range.maxId());
        assertNull(range.minIdText());
    }

    @Test
    void readSemiOpenRange_FromSpelValues_IntegerLike() {
        SemiOpenPkRange range = PartitionStepContextSupport.readSemiOpenRange(5L, 15L, true);
        assertEquals(5L, range.minId());
        assertEquals(15L, range.maxId());
    }

    @Test
    void readSemiOpenRange_Text_ReadsStringBounds() {
        ExecutionContext ctx = new ExecutionContext();
        ctx.putString(ColumnRangePartitioner.MIN_ID, "abc");
        ctx.putString(ColumnRangePartitioner.MAX_ID, "xyz");

        SemiOpenPkRange range = PartitionStepContextSupport.readSemiOpenRange(ctx, false);

        assertEquals("abc", range.minIdText());
        assertEquals("xyz", range.maxIdText());
        assertNull(range.minId());
    }
}