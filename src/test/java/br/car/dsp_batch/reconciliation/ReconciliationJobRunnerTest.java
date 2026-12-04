package br.car.dsp_batch.reconciliation;

import br.car.dsp_batch.aoi.config.AreaOfInterestConfig;
import br.car.dsp_batch.aoi.introspection.AreaOfInterestIntrospectionService;
import br.car.dsp_batch.aoi.metadata.AreaOfInterestMetadataRegistry;
import br.car.dsp_batch.aoi.metadata.AreaOfInterestTableMetadata;
import br.car.dsp_batch.batch.config.JobTableConfig;
import br.car.dsp_batch.layer.config.LayersProperties;
import br.car.dsp_batch.layer.metadata.ColumnMetadata;
import br.car.dsp_batch.layer.metadata.QualifiedTable;
import br.car.dsp_batch.sync.SyncKeys;
import br.car.dsp_batch.sync.WatermarkTableSpec;
import br.car.dsp_batch.temporal.TemporalTestFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import javax.sql.DataSource;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ReconciliationJobRunnerTest {

    private JobLauncher jobLauncher;
    private OrphanReconciliationJobFactory jobFactory;
    private ReconciliationTableSpecResolver specResolver;
    private LayerReconciliationJobFactory layerReconciliationJobFactory;
    private LayersProperties layersProperties;
    private AreaOfInterestMetadataRegistry metadataRegistry;
    private ReconciliationJobRunner runner;

    @BeforeEach
    void setUp() {
        jobLauncher = mock(JobLauncher.class);
        JobRepository jobRepository = mock(JobRepository.class);
        PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
        DataSource source = mock(DataSource.class);
        DataSource target = mock(DataSource.class);
        DataSource geo = mock(DataSource.class);
        jobFactory = mock(OrphanReconciliationJobFactory.class);
        specResolver = mock(ReconciliationTableSpecResolver.class);
        layerReconciliationJobFactory = mock(LayerReconciliationJobFactory.class);
        layersProperties = mock(LayersProperties.class);
        metadataRegistry = new AreaOfInterestMetadataRegistry();
        AreaOfInterestIntrospectionService introspection = mock(AreaOfInterestIntrospectionService.class);
        AreaOfInterestConfig aoiConfig = new AreaOfInterestConfig();
        JobTableConfig l1 = mock(JobTableConfig.class);
        JobTableConfig l2 = mock(JobTableConfig.class);
        JobTableConfig l3 = mock(JobTableConfig.class);

        runner = new ReconciliationJobRunner(
                jobLauncher,
                jobRepository,
                transactionManager,
                source,
                target,
                geo,
                jobFactory,
                specResolver,
                layerReconciliationJobFactory,
                layersProperties,
                metadataRegistry,
                introspection,
                aoiConfig,
                l1,
                l2,
                l3);

        ReflectionTestUtils.setField(runner, "runReconciliationJobs", false);
        ReflectionTestUtils.setField(runner, "skipAdminUnitReconciliation", true);
    }

    @Test
    void run_Disabled_DoesNotLaunch() throws Exception {
        runner.run();
        verify(jobLauncher, never()).run(any(), any());
    }

    @Test
    void run_SkipAdminUnits_RunsAoiReconciliationOnly() throws Exception {
        ReflectionTestUtils.setField(runner, "runReconciliationJobs", true);
        metadataRegistry.put(SyncKeys.AREA_OF_INTEREST, sampleAoiMetadata());
        when(layersProperties.enabledLayers()).thenReturn(List.of());

        Job aoiJob = mock(Job.class);
        when(aoiJob.getName()).thenReturn(ReconciliationJobRunner.AREA_OF_INTEREST_RECONCILIATION_JOB);
        when(jobFactory.buildJob(any(), any(), any(), any(), any(), anyString(), anyString(), any()))
                .thenReturn(aoiJob);

        JobExecution completed = new JobExecution(1L);
        completed.setStatus(BatchStatus.COMPLETED);
        when(jobLauncher.run(eq(aoiJob), any())).thenReturn(completed);

        runner.run();

        verify(jobLauncher, times(1)).run(any(), any());
        verify(specResolver, never()).fromJobTableConfig(any(), any());
        verify(jobFactory, times(1)).buildJob(any(), any(), any(), any(), any(), anyString(), anyString(),
                any(WatermarkTableSpec.class));
    }

    @Test
    void run_JobFailure_ThrowsIllegalStateException() throws Exception {
        ReflectionTestUtils.setField(runner, "runReconciliationJobs", true);
        metadataRegistry.put(SyncKeys.AREA_OF_INTEREST, sampleAoiMetadata());
        when(layersProperties.enabledLayers()).thenReturn(List.of());

        Job aoiJob = mock(Job.class);
        when(aoiJob.getName()).thenReturn(ReconciliationJobRunner.AREA_OF_INTEREST_RECONCILIATION_JOB);
        when(jobFactory.buildJob(any(), any(), any(), any(), any(), anyString(), anyString(), any()))
                .thenReturn(aoiJob);

        JobExecution failed = new JobExecution(2L);
        failed.setStatus(BatchStatus.COMPLETED);
        failed.addFailureException(new RuntimeException("worker error"));
        when(jobLauncher.run(eq(aoiJob), any())).thenReturn(failed);

        assertThrows(IllegalStateException.class, () -> invokeRun(runner));
    }

    private static void invokeRun(org.springframework.boot.CommandLineRunner runner) {
        try {
            runner.run();
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static AreaOfInterestTableMetadata sampleAoiMetadata() {
        return new AreaOfInterestTableMetadata(
                SyncKeys.AREA_OF_INTEREST,
                "area-of-interest",
                new QualifiedTable("public", "japan_buildings"),
                new QualifiedTable("dsp", "area_of_interest"),
                "osm_id",
                TemporalTestFixtures.timestamptz("created_at"),
                TemporalTestFixtures.timestamptz("updated_at"),
                "area_of_interest_id",
                null,
                "geom",
                4326,
                List.of(new ColumnMetadata("osm_id", "int8", null, null, null, false, false)),
                List.of(),
                "1=1");
    }
}