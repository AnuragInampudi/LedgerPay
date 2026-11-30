package com.ledgerpay.batch.job;

import java.time.Clock;

import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.listener.JobExecutionListener;
import org.springframework.stereotype.Component;

import com.ledgerpay.batch.repository.ReconDao;

/**
 * If the reconciliation job fails, its RECON_RUNS row must not stay RUNNING for ever. This
 * listener marks it FAILED. A successful restart sets it to COMPLETED (step finishRun).
 */
@Component
public class ReconRunFailureListener implements JobExecutionListener {

    private final ReconDao reconDao;
    private final Clock clock;

    public ReconRunFailureListener(ReconDao reconDao, Clock clock) {
        this.reconDao = reconDao;
        this.clock = clock;
    }

    @Override
    public void afterJob(JobExecution jobExecution) {
        boolean failed = jobExecution.getStatus() == BatchStatus.FAILED;
        boolean runWasCreated = jobExecution.getExecutionContext().containsKey(ReconciliationJobConfig.RUN_ID);
        if (failed && runWasCreated) {
            reconDao.markFailed(jobExecution.getExecutionContext().getLong(ReconciliationJobConfig.RUN_ID), clock.instant());
        }
    }
}
