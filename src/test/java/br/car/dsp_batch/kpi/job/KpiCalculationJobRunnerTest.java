package br.car.dsp_batch.kpi.job;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KpiCalculationJobRunnerTest {

    private JobLauncher jobLauncher;
    private KpiCalculationJobFactory jobFactory;
    private KpiCalculationJobRunner runner;

    @BeforeEach
    void setUp() {
        jobLauncher = mock(JobLauncher.class);
        jobFactory = mock(KpiCalculationJobFactory.class);
        runner = new KpiCalculationJobRunner(jobLauncher, jobFactory);
        ReflectionTestUtils.setField(runner, "runKpiJob", false);
    }

    @Test
    void run_Disabled_DoesNotLaunch() throws Exception {
        runner.run();
        verify(jobLauncher, never()).run(any(), any());
        verify(jobFactory, never()).createJob();
    }

    @Test
    void run_Enabled_CompletesSuccessfully() throws Exception {
        ReflectionTestUtils.setField(runner, "runKpiJob", true);
        Job job = mock(Job.class);
        when(job.getName()).thenReturn("kpiCalculationJob");
        when(jobFactory.createJob()).thenReturn(job);

        JobExecution execution = new JobExecution(1L);
        execution.setStatus(BatchStatus.COMPLETED);
        when(jobLauncher.run(eq(job), any())).thenReturn(execution);

        runner.run();

        verify(jobFactory).createJob();
        verify(jobLauncher).run(eq(job), any());
    }

    @Test
    void run_JobReportsFailure_ThrowsIllegalStateException() throws Exception {
        ReflectionTestUtils.setField(runner, "runKpiJob", true);
        Job job = mock(Job.class);
        when(job.getName()).thenReturn("kpiCalculationJob");
        when(jobFactory.createJob()).thenReturn(job);

        JobExecution execution = new JobExecution(2L);
        execution.setStatus(BatchStatus.COMPLETED);
        execution.addFailureException(new RuntimeException("KPI step failed"));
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