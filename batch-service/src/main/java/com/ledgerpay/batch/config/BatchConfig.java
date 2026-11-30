package com.ledgerpay.batch.config;

import org.springframework.boot.batch.autoconfigure.BatchTaskExecutor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * How jobs are launched.
 *
 * <p>Spring Boot creates the JobRepository (in the BATCH_ tables) and the JobOperator. By
 * default the operator runs a job on the calling thread: an HTTP request that starts a job would
 * hang until the job is done. Giving Boot an executor marked {@link BatchTaskExecutor} makes the
 * operator start the job on another thread and return at once - which is what lets the API answer
 * "202 Accepted" with an execution ID.
 */
@Configuration
@EnableScheduling
public class BatchConfig {

    @Bean
    @BatchTaskExecutor
    TaskExecutor batchTaskExecutor() {
        SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor("job-");
        executor.setVirtualThreads(true); // a job mostly waits for the database
        return executor;
    }
}
