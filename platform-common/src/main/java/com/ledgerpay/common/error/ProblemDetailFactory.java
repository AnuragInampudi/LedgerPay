package com.ledgerpay.common.error;

import java.net.URI;
import java.time.Clock;
import java.util.Locale;

import org.slf4j.MDC;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;

import com.ledgerpay.common.logging.MdcKeys;

/**
 * The single place where a LedgerPay error body is built.
 *
 * <p>Errors are produced in two different places - by {@link GlobalExceptionHandler} for
 * exceptions thrown from controllers, and by {@code SecurityProblemHandler} for requests that
 * Spring Security rejects before they reach a controller. Both use this factory, so a client
 * always sees the same JSON shape.
 */
public class ProblemDetailFactory {

    private static final String TYPE_BASE = "https://ledgerpay.dev/errors/";

    private final Clock clock;

    public ProblemDetailFactory(Clock clock) {
        this.clock = clock;
    }

    /**
     * @param errorCode  stable machine-readable code, e.g. {@code INSUFFICIENT_FUNDS}
     * @param requestUri path of the failed request; becomes {@code instance}
     */
    public ProblemDetail create(HttpStatusCode status, String errorCode, String title, String detail, String requestUri) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(URI.create(TYPE_BASE + errorCode.toLowerCase(Locale.ROOT).replace('_', '-')));
        problem.setTitle(title);
        problem.setInstance(URI.create(requestUri));
        // setProperty adds our own fields next to the standard ones in the JSON
        problem.setProperty("errorCode", errorCode);
        problem.setProperty("correlationId", MDC.get(MdcKeys.CORRELATION_ID));
        problem.setProperty("timestamp", clock.instant().toString());
        return problem;
    }
}
