package br.car.dsp_batch.batch.config;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.boot.CommandLineRunner;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JobRunnerTest {

    private JobLauncher jobLauncher;
    private Job level1Job;
    private Job level2Job;
    private Job level3Job;
    private Job aoiJob;
    private JobRunner runner;

    @BeforeEach
    void setUp() {
        jobLauncher = mock(JobLauncher.class);
        level1Job = mockJob("adminUnitLevel1GeoserverJob");
        level2Job = mockJob("adminUnitLevel2GeoserverJob");
        level3Job = mockJob("adminUnitLevel3GeoserverJob");
        aoiJob = mockJob("areaOfInterestGeoserverJob");
        runner = new JobRunner(jobLauncher, level1Job, level2Job, level3Job, aoiJob);
        setAllJobsEnabled(false);
    }

    @Test
    void run_AllJobsDisabled_DoesNotLaunch() throws Exception {
        runner.run();

        verify(jobLauncher, never()).run(any(), any());
    }

    @Test
    void run_EnabledJobCompletes_LaunchesOnce() throws Exception { // JobLauncher.run
        ReflectionTestUtils.setField(runner, "runAreaOfInterest", true);
        JobExecution execution = completedExecution();
        when(jobLauncher.run(eq(aoiJob), any())).thenReturn(execution);

        runner.run();

        verify(jobLauncher).run(eq(aoiJob), any());
    }

    @Test
    void run_EnabledJobFailed_ThrowsViaJobRunGuard() throws Exception {
        ReflectionTestUtils.setField(runner, "runLevel1", true);
        JobExecution execution = new JobExecution(10L);
        execution.setStatus(BatchStatus.FAILED);
        when(jobLauncher.run(eq(level1Job), any())).thenReturn(execution);

        assertThrows(IllegalStateException.class, () -> invokeRun(runner));
    }

    @Test
    void run_OnlyRunsEnabledJobsInOrder() throws Exception {
        ReflectionTestUtils.setField(runner, "runLevel2", true);
        ReflectionTestUtils.setField(runner, "runLevel3", true);
        when(jobLauncher.run(any(), any())).thenReturn(completedExecution());

        assertDoesNotThrow(() -> runner.run());

        verify(jobLauncher).run(eq(level2Job), any());
        verify(jobLauncher).run(eq(level3Job), any());
        verify(jobLauncher, never()).run(eq(level1Job), any());
        verify(jobLauncher, never()).run(eq(aoiJob), any());
    }

    private void setAllJobsEnabled(boolean enabled) {
        ReflectionTestUtils.setField(runner, "runLevel1", enabled);
        ReflectionTestUtils.setField(runner, "runLevel2", enabled);
        ReflectionTestUtils.setField(runner, "runLevel3", enabled);
        ReflectionTestUtils.setField(runner, "runAreaOfInterest", enabled);
    }

    private static Job mockJob(String name) {
        Job job = mock(Job.class);
        when(job.getName()).thenReturn(name);
        return job;
    }

    private static JobExecution completedExecution() {
        JobExecution execution = new JobExecution(1L);
        execution.setStatus(BatchStatus.COMPLETED);
        return execution;
    }

    private static void invokeRun(CommandLineRunner runner) {
        try {
            runner.run();
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}