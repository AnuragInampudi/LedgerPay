package com.ledgerpay.batch.api;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.ledgerpay.batch.service.JobRunService;
import com.ledgerpay.batch.service.JobRunService.JobRunView;
import com.ledgerpay.batch.service.ReconQueryService;
import com.ledgerpay.batch.service.ReconQueryService.ReconRunView;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Administrator endpoints for the batch jobs. Everything under {@code /api/v1/admin/**} requires
 * the ADMIN role (SecurityConfig).
 */
@RestController
@RequestMapping("/api/v1/admin")
@Tag(name = "Batch jobs")
@SecurityRequirement(name = "bearer-jwt")
public class JobController {

    /** Body of "start a job": the job parameters, all as text. */
    public record StartJobRequest(Map<String, String> params) {
    }

    public record JobStarted(long executionId) {
    }

    private final JobRunService jobRuns;
    private final ReconQueryService reconQueries;

    public JobController(JobRunService jobRuns, ReconQueryService reconQueries) {
        this.jobRuns = jobRuns;
        this.reconQueries = reconQueries;
    }

    /**
     * 202 Accepted, not 201: the job has been started, not finished. The caller asks for the
     * outcome with the execution ID.
     */
    @PostMapping("/jobs/{jobName}/runs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Start dailyReconciliationJob {businessDate} or monthlyStatementJob {period}")
    public JobStarted start(@PathVariable String jobName, @RequestBody(required = false) StartJobRequest request) {
        return new JobStarted(jobRuns.start(jobName, request == null ? null : request.params()));
    }

    @GetMapping("/jobs/{jobName}/runs/{executionId}")
    @Operation(summary = "Status of a run with the counters of each step")
    public JobRunView status(@PathVariable String jobName, @PathVariable long executionId) {
        return jobRuns.status(jobName, executionId);
    }

    @PostMapping("/jobs/{jobName}/runs/{executionId}/restart")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Continue a failed run where it stopped")
    public JobStarted restart(@PathVariable String jobName, @PathVariable long executionId) {
        return new JobStarted(jobRuns.restart(jobName, executionId));
    }

    @GetMapping("/recon/runs")
    @Operation(summary = "Reconciliation runs of a business date with their discrepancies")
    public List<ReconRunView> reconciliationRuns(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return reconQueries.runsOn(date);
    }
}
