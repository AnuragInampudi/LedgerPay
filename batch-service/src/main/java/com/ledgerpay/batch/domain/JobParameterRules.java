package com.ledgerpay.batch.domain;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Map;

/**
 * Checks the parameters of a job before it is started, so a typing mistake is answered with a
 * clear message instead of a job that fails halfway.
 */
public final class JobParameterRules {

    public static final String RECONCILIATION_JOB = "dailyReconciliationJob";
    public static final String STATEMENT_JOB = "monthlyStatementJob";
    public static final String BUSINESS_DATE = "businessDate";
    public static final String PERIOD = "period";

    private JobParameterRules() {
    }

    /** @throws IllegalArgumentException with a message that can be shown to the caller */
    public static void validate(String jobName, Map<String, String> parameters) {
        switch (jobName) {
            case RECONCILIATION_JOB -> parseBusinessDate(parameters.get(BUSINESS_DATE));
            case STATEMENT_JOB -> StatementPeriod.parse(parameters.get(PERIOD));
            default -> throw new IllegalArgumentException("Unknown job: " + jobName);
        }
    }

    public static LocalDate parseBusinessDate(String text) {
        if (text == null) {
            throw new IllegalArgumentException("businessDate is required, for example 2026-11-30");
        }
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("businessDate must look like 2026-11-30");
        }
    }
}
