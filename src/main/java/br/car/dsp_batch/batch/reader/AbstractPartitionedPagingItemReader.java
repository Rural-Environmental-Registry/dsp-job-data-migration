package br.car.dsp_batch.batch.reader;

import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.item.database.JdbcPagingItemReader;

import javax.sql.DataSource;
import java.util.HashMap;
import java.util.Map;

/**
 * Base paginated reader. Subclasses bind partition bounds on the PK column.
 */
@Slf4j
public abstract class AbstractPartitionedPagingItemReader<T> extends JdbcPagingItemReader<T> {

    protected AbstractPartitionedPagingItemReader(DataSource dataSource, int pageSize) {
        super();
        this.setDataSource(dataSource);
        this.setPageSize(pageSize);
    }

    /**
     * Administrative unit jobs: {@code CAST(pk AS BIGINT) >= :minId AND <= :maxId}.
     */
    protected AbstractPartitionedPagingItemReader(DataSource dataSource,
                                                  Long minId,
                                                  Long maxId,
                                                  int pageSize) {
        this(dataSource, pageSize);
        if (minId != null && maxId != null) {
            log.info("Configuring reader with inclusive ID range: {}-{}", minId, maxId);
            Map<String, Object> parameterValues = new HashMap<>();
            parameterValues.put("minId", minId);
            parameterValues.put("maxId", maxId);
            this.setParameterValues(parameterValues);
        } else {
            log.info("Configuring reader without an ID range (full partition scan).");
        }
    }

    /**
     * AOI and layer jobs: {@code pk >= :minId AND pk < :maxId} when each bound is present.
     */
    protected AbstractPartitionedPagingItemReader(DataSource dataSource,
                                                  SemiOpenPkRange range,
                                                  int pageSize) {
        this(dataSource, pageSize);
        Map<String, Object> parameterValues = new HashMap<>();
        if (range.minId() != null) {
            parameterValues.put("minId", range.minId());
        } else if (range.minIdText() != null && !range.minIdText().isBlank()) {
            parameterValues.put("minId", range.minIdText());
        }
        if (range.maxId() != null) {
            parameterValues.put("maxId", range.maxId());
        } else if (range.maxIdText() != null && !range.maxIdText().isBlank()) {
            parameterValues.put("maxId", range.maxIdText());
        }
        if (!parameterValues.isEmpty()) {
            log.info("Configuring reader with semi-open PK range: {}", range);
            this.setParameterValues(parameterValues);
        } else {
            log.info("Configuring reader without an ID range (full partition scan).");
        }
    }

    protected static void appendSemiOpenPkFilter(StringBuilder where,
                                               String partitionColumn,
                                               boolean hasMin,
                                               boolean hasMax) {
        if (hasMin) {
            where.append(" AND ").append(partitionColumn).append(" >= :minId");
        }
        if (hasMax) {
            where.append(" AND ").append(partitionColumn).append(" < :maxId");
        }
    }
}