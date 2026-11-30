package com.ledgerpay.batch;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Entry point of batch-service: the scheduled, whole-table work of LedgerPay.
 *
 * <ul>
 *   <li>dailyReconciliationJob - checks every account balance against the ledger</li>
 *   <li>monthlyStatementJob - writes a statement per account and announces it with an event</li>
 * </ul>
 * The other services answer one request at a time; this one processes all accounts in one go,
 * in chunks, and can continue after a failure where it stopped (Spring Batch).
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class BatchServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(BatchServiceApplication.class, args);
    }
}
