package com.ledgerpay.batch.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * Settings of the batch jobs ({@code ledgerpay.batch.*}).
 *
 * @param ledgerSchema         the Oracle schema that holds ACCOUNTS, JOURNAL_ENTRIES and
 *                             LEDGER_ENTRIES. It becomes part of SQL text (a schema name cannot be
 *                             a bind parameter), so only letters, digits and underscore are allowed.
 * @param outputDir            where the CSV reports and statements are written
 * @param gridSize             into how many partitions the statement job splits the accounts
 * @param reconciliationChunk  accounts per transaction in the reconciliation job
 * @param statementChunk       accounts per transaction in a statement partition
 * @param outboxBatchSize      events sent to the broker per transaction
 * @param outboxMaxAttempts    failed sends before an event is parked as FAILED
 */
@Validated
@ConfigurationProperties(prefix = "ledgerpay.batch")
public record BatchJobProperties(
        @NotBlank @Pattern(regexp = "[A-Za-z0-9_]+") String ledgerSchema,
        @NotBlank String outputDir,
        @Min(1) @Max(32) int gridSize,
        @Min(1) int reconciliationChunk,
        @Min(1) int statementChunk,
        @Min(1) int outboxBatchSize,
        @Min(1) int outboxMaxAttempts) {
}
