package com.ledgerpay.batch.job;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.listener.JobExecutionListener;
import org.springframework.stereotype.Component;

import com.ledgerpay.common.logging.MdcKeys;

/**
 * Logs the start and the end of every job, and puts the job name and execution ID into the
 * logging MDC so the log lines written on the job's thread can be found by them.
 */
@Component
public class JobLoggingListener implements JobExecutionListener {

    private static final Logger log = LoggerFactory.getLogger(JobLoggingListener.class);

    @Override
    public void beforeJob(JobExecution jobExecution) {
        MDC.put(MdcKeys.JOB_NAME, jobExecution.getJobInstance().getJobName());
        MDC.put(MdcKeys.JOB_EXECUTION_ID, String.valueOf(jobExecution.getId()));
        log.info("Job started with parameters {}", jobExecution.getJobParameters());
    }

    @Override
    public void afterJob(JobExecution jobExecution) {
        log.info("Job ended with status {}", jobExecution.getStatus());
        MDC.remove(MdcKeys.JOB_NAME);
        MDC.remove(MdcKeys.JOB_EXECUTION_ID);
    }
}
