package br.car.dsp_batch.layer.job;

import br.car.dsp_batch.layer.config.LayerConfig;
import br.car.dsp_batch.layer.config.LayersProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LayerMigrationJobRunnerTest {

    private JobLauncher jobLauncher;
    private LayerMigrationJobFactory jobFactory;
    private LayersProperties layersProperties;
    private LayerMigrationJobRunner runner;

    @BeforeEach
    void setUp() {
        jobLauncher = mock(JobLauncher.class);
        jobFactory = mock(LayerMigrationJobFactory.class);
        layersProperties = mock(LayersProperties.class);
        runner = new LayerMigrationJobRunner(jobLauncher, jobFactory, layersProperties);
        ReflectionTestUtils.setField(runner, "runLayerJobs", false);
    }

    @Test
    void run_Disabled_DoesNotLaunch() throws Exception {
        runner.run();
        verify(jobLauncher, never()).run(any(), any());
    }

    @Test
    void run_NoEnabledLayers_DoesNotLaunch() throws Exception {
        ReflectionTestUtils.setField(runner, "runLayerJobs", true);
        when(layersProperties.enabledLayers()).thenReturn(List.of());

        runner.run();

        verify(jobLauncher, never()).run(any(), any());
    }

    @Test
    void run_EnabledLayerCompletes_LaunchesJob() throws Exception {
        ReflectionTestUtils.setField(runner, "runLayerJobs", true);
        LayerConfig config = new LayerConfig();
        config.setSourceTable("public.features");
        when(layersProperties.enabledLayers()).thenReturn(List.of(config));

        Job job = mock(Job.class);
        when(job.getName()).thenReturn("layerMigrationJob");
        when(jobFactory.createJob(config)).thenReturn(job);

        JobExecution execution = new JobExecution(1L);
        execution.setStatus(BatchStatus.COMPLETED);
        when(jobLauncher.run(eq(job), any())).thenReturn(execution);

        runner.run();

        verify(jobLauncher).run(eq(job), any());
    }

    @Test
    void run_JobFailed_ThrowsViaJobRunGuard() throws Exception {
        ReflectionTestUtils.setField(runner, "runLayerJobs", true);
        LayerConfig config = new LayerConfig();
        config.setSourceTable("public.features");
        when(layersProperties.enabledLayers()).thenReturn(List.of(config));
        Job job = mock(Job.class);
        when(job.getName()).thenReturn("layerMigrationJob");
        when(jobFactory.createJob(config)).thenReturn(job);

        JobExecution execution = new JobExecution(2L);
        execution.setStatus(BatchStatus.FAILED);
        when(jobLauncher.run(eq(job), any())).thenReturn(execution);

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
}