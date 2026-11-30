package com.ledgerpay.common.logging;

/**
 * Names of the values LedgerPay puts into the logging MDC.
 *
 * <p>MDC ("Mapped Diagnostic Context") is a small map that SLF4J keeps per thread. Whatever is in
 * it is added to every log line written by that thread, e.g. {@code %X{correlationId}} in a
 * Logback pattern. One constant per key avoids typos between the code and the log pattern.
 */
public final class MdcKeys {

    public static final String CORRELATION_ID = "correlationId";
    public static final String USER_ID = "userId";
    public static final String EVENT_ID = "eventId";
    public static final String JOB_NAME = "jobName";
    public static final String JOB_EXECUTION_ID = "jobExecutionId";

    private MdcKeys() {
        // constants only
    }
}
