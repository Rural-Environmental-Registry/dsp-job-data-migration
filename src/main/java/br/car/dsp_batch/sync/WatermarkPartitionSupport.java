package br.car.dsp_batch.sync;

import br.car.dsp_batch.batch.partitioner.ColumnRangePartitioner;
import br.car.dsp_batch.temporal.WatermarkColumnSpec;

import javax.sql.DataSource;
import java.time.Instant;

/**
 * Shared helpers for watermark-aware range partitioning.
 */
public final class WatermarkPartitionSupport {

    private WatermarkPartitionSupport() {
    }

    public static String resolveWhereClause(String configWhere,
                                            WatermarkColumnSpec creationDateColumn,
                                            WatermarkColumnSpec updatedAtColumn,
                                            Instant watermark) {
        return WatermarkSql.combineWhere(
                configWhere,
                WatermarkSql.buildChangeDetectionFilter(
                        creationDateColumn, updatedAtColumn, watermark)
        );
    }

    public static ColumnRangePartitioner columnRangePartitioner(
            DataSource sourceDataSource,
            String sourceTable,
            String partitionColumn,
            String whereClause,
            String primaryKeyUdtName,
            ColumnRangePartitioner.RangeBoundaryStyle boundaryStyle) {
        return new ColumnRangePartitioner(
                sourceDataSource,
                sourceTable,
                partitionColumn,
                whereClause,
                primaryKeyUdtName,
                boundaryStyle
        );
    }
}
