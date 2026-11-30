package com.ledgerpay.batch.service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.InvalidJobParametersException;
import org.springframework.batch.core.job.parameters.JobParameter;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobExecutionAlreadyRunningException;
import org.springframework.batch.core.launch.JobInstanceAlreadyCompleteException;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.launch.JobRestartException;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Service;

import com.ledgerpay.batch.domain.JobParameterRules;
import com.ledgerpay.common.error.BusinessRuleException;
import com.ledgerpay.common.error.ConflictException;
import com.ledgerpay.common.error.NotFoundException;

/**
 * Starts, inspects and restarts jobs for the admin API.
 *
 * <p>Two Spring Batch words that matter here:
 * <ul>
 *   <li><b>Job instance</b> = a job + its identifying parameters ("reconciliation for
 *       2026-11-30"). It can succeed only once.</li>
 *   <li><b>Job execution</b> = one attempt to run an instance. A failed instance can have several:
 *       the first attempt and its restarts.</li>
 * </ul>
 * So "start" with the parameters of an instance that already COMPLETED is refused (409), and
 * "restart" creates a new execution of the same instance that continues where the old one failed.
 *
 * <p>{@link JobOperator} is Spring Batch 6's entry point for this (JobLauncher is deprecated).
 * It is configured with an asynchronous executor (see BatchConfig), so {@code start} returns as
 * soon as the execution exists; the job itself runs in the background.
 */
@Service
public class JobRunService {

    /** What the API tells about one execution. */
    public record JobRunView(long executionId, String jobName, String status, String exitCode,
                             Map<String, String> parameters, Instant startedAt, Instant endedAt,
                             List<StepView> steps) {
    }

    /** The counters Spring Batch keeps for every step execution. */
    public record StepView(String name, String status, long readCount, long writeCount, long filterCount,
                           long skipCount, long commitCount, long rollbackCount) {
    }

    private final JobOperator jobOperator;
    private final JobRepository jobRepository;
    /** Spring fills this map with every Job bean, keyed by bean name (= job name). */
    private final Map<String, Job> jobs;

    public JobRunService(JobOperator jobOperator, JobRepository jobRepository, Map<String, Job> jobs) {
        this.jobOperator = jobOperator;
        this.jobRepository = jobRepository;
        this.jobs = jobs;
    }

    /** @return the ID of the new job execution */
    public long start(String jobName, Map<String, String> parameters) {
        Job job = jobNamed(jobName);
        Map<String, String> given = parameters == null ? Map.of() : parameters;
        try {
            JobParameterRules.validate(jobName, given);
        } catch (IllegalArgumentException invalid) {
            throw new BusinessRuleException("INVALID_JOB_PARAMETERS", invalid.getMessage());
        }

        JobParametersBuilder builder = new JobParametersBuilder();
        given.forEach(builder::addString); // every parameter is identifying: it is part of "which instance"
        try {
            return jobOperator.start(job, builder.toJobParameters()).getId();
        } catch (JobInstanceAlreadyCompleteException e) {
            throw new ConflictException("JOB_ALREADY_COMPLETED",
                    "This job already completed with these parameters. Nothing is left to run");
        } catch (JobExecutionAlreadyRunningException e) {
            throw new ConflictException("JOB_ALREADY_RUNNING", "This job is already running with these parameters");
        } catch (JobRestartException e) {
            throw new ConflictException("JOB_NOT_RESTARTABLE", "The earlier run of this job cannot be continued");
        } catch (InvalidJobParametersException e) {
            throw new BusinessRuleException("INVALID_JOB_PARAMETERS", e.getMessage());
        }
    }

    public JobRunView status(String jobName, long executionId) {
        return toView(executionOf(jobName, executionId));
    }

    /**
     * Continues a FAILED or STOPPED execution. Steps that completed are not run again; a chunk
     * step goes on after its last committed chunk.
     *
     * @return the ID of the NEW execution
     */
    public long restart(String jobName, long executionId) {
        JobExecution failed = executionOf(jobName, executionId);
        try {
            return jobOperator.restart(failed).getId();
        } catch (JobRestartException e) {
            throw new ConflictException("JOB_NOT_RESTARTABLE",
                    "Only a failed or stopped run can be restarted; this one is " + failed.getStatus());
        }
    }

    private Job jobNamed(String jobName) {
        Job job = jobs.get(jobName);
        if (job == null) {
            throw new NotFoundException("JOB_NOT_FOUND", "There is no job named " + jobName);
        }
        return job;
    }

    private JobExecution executionOf(String jobName, long executionId) {
        jobNamed(jobName);
        JobExecution execution;
        try {
            execution = jobRepository.getJobExecution(executionId);
        } catch (EmptyResultDataAccessException unknownId) {
            // The JDBC job repository of Spring Batch 6 answers an unknown ID with this exception, not with null.
            execution = null;
        }
        if (execution == null || !execution.getJobInstance().getJobName().equals(jobName)) {
            throw new NotFoundException("JOB_EXECUTION_NOT_FOUND", "Job " + jobName + " has no run " + executionId);
        }
        return execution;
    }

    private static JobRunView toView(JobExecution execution) {
        Map<String, String> parameters = new TreeMap<>(); // sorted, so the JSON is stable
        for (JobParameter<?> parameter : execution.getJobParameters()) {
            parameters.put(parameter.name(), String.valueOf(parameter.value()));
        }
        List<StepView> steps = execution.getStepExecutions().stream()
                .map(JobRunService::toView)
                .toList();
        return new JobRunView(execution.getId(), execution.getJobInstance().getJobName(),
                execution.getStatus().name(), execution.getExitStatus().getExitCode(), parameters,
                toInstant(execution.getStartTime()), toInstant(execution.getEndTime()), steps);
    }

    private static StepView toView(StepExecution step) {
        return new StepView(step.getStepName(), step.getStatus().name(), step.getReadCount(), step.getWriteCount(),
                step.getFilterCount(), step.getSkipCount(), step.getCommitCount(), step.getRollbackCount());
    }

    /** Spring Batch records times as LocalDateTime in the zone of the JVM; the API answers in UTC instants. */
    private static Instant toInstant(LocalDateTime time) {
        return time == null ? null : time.atZone(ZoneId.systemDefault()).toInstant();
    }

    /** Used by tests and the scheduler: build parameters the same way the API does. */
    public static JobParameters parametersOf(Map<String, String> values) {
        JobParametersBuilder builder = new JobParametersBuilder();
        values.forEach(builder::addString);
        return builder.toJobParameters();
    }
}
