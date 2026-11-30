package com.ledgerpay.common.logging;

import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.MDC;

/**
 * Puts values into the MDC and guarantees they are taken out again.
 *
 * <pre>{@code
 * try (MdcScope ignored = MdcScope.with(MdcKeys.CORRELATION_ID, id)) {
 *     // every log line written here carries the correlation id
 * }   // close() runs here, even if an exception was thrown
 * }</pre>
 *
 * <p>Why cleaning up matters: servers reuse threads. A value left in the MDC would show up in the
 * log lines of the NEXT, unrelated request handled by the same thread. try-with-resources is the
 * compiler-checked form of "try { ... } finally { MDC.remove(...) }".
 */
public final class MdcScope implements AutoCloseable {

    /** For each key we set: the value it had before (null = it was absent). */
    private final Map<String, String> previousValues = new LinkedHashMap<>();

    private MdcScope() {
    }

    public static MdcScope with(String key, String value) {
        return new MdcScope().and(key, value);
    }

    /** Adds another value to the same scope. A null value is ignored. */
    public MdcScope and(String key, String value) {
        if (value != null) {
            previousValues.putIfAbsent(key, MDC.get(key));
            MDC.put(key, value);
        }
        return this;
    }

    /** Restores every key to what it was before this scope was opened. */
    @Override
    public void close() {
        previousValues.forEach((key, previous) -> {
            if (previous == null) {
                MDC.remove(key);
            } else {
                MDC.put(key, previous);
            }
        });
    }
}
