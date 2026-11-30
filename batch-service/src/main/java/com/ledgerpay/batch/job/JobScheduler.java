package com.ledgerpay.batch.job;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.ledgerpay.batch.domain.JobParameterRules;
import com.ledgerpay.batch.messaging.StatementOutboxPublisher;
import com.ledgerpay.batch.service.JobRunService;
import com.ledgerpay.common.error.LedgerPayException;

/**
 * Starts the jobs on a timetable (cron expressions, evaluated in UTC):
 * reconciliation every night for the day before, statements on the 1st for the month before.
 *
 * <p>If two instances of this service fire at the same time, both ask for the same job instance
 * (same parameters). Spring Batch lets only one of them run it; the other is told "already
 * running" or "already completed", which is logged and ignored.
 *
 * <p>Switched off in tests ({@code ledgerpay.batch.scheduling.enabled=false}).
 */
@Component
@ConditionalOnProperty(name = "ledgerpay.batch.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class JobScheduler {

    private static final Logger log = LoggerFactory.getLogger(JobScheduler.class);

    private final JobRunService jobRuns;
    private final StatementOutboxPublisher outboxPublisher;
    private final Clock clock;

    public JobScheduler(JobRunService jobRuns, StatementOutboxPublisher outboxPublisher, Clock clock) {
        this.jobRuns = jobRuns;
        this.outboxPublisher = outboxPublisher;
        this.clock = clock;
    }

    @Scheduled(cron = "${ledgerpay.batch.scheduling.reconciliation-cron:0 30 1 * * *}", zone = "UTC")
    public void reconcileYesterday() {
        LocalDate yesterday = LocalDate.now(clock.withZone(ZoneOffset.UTC)).minusDays(1);
        start(JobParameterRules.RECONCILIATION_JOB, Map.of(JobParameterRules.BUSINESS_DATE, yesterday.toString()));
    }

    @Scheduled(cron = "${ledgerpay.batch.scheduling.statement-cron:0 0 2 1 * *}", zone = "UTC")
    public void statementsForLastMonth() {
        YearMonth lastMonth = YearMonth.now(clock.withZone(ZoneOffset.UTC)).minusMonths(1);
        start(JobParameterRules.STATEMENT_JOB, Map.of(JobParameterRules.PERIOD, lastMonth.toString()));
    }

    /** Events the statement job could not send (broker down) are sent as soon as the broker is back. */
    @Scheduled(fixedDelayString = "${ledgerpay.batch.scheduling.outbox-delay:30s}")
    public void publishLeftOverEvents() {
        outboxPublisher.publishAll();
    }

    private void start(String jobName, Map<String, String> parameters) {
        try {
            long executionId = jobRuns.start(jobName, parameters);
            log.info("Scheduled start of {} {} as execution {}", jobName, parameters, executionId);
        } catch (LedgerPayException alreadyHandled) {
            log.info("Scheduled start of {} {} skipped: {}", jobName, parameters, alreadyHandled.getMessage());
        }
    }
}
