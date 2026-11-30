package com.ledgerpay.common.error;

import java.util.List;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;

/**
 * Turns every exception that leaves a controller into one JSON error format: RFC 9457
 * "Problem Details" ({@code application/problem+json}), extended with {@code errorCode},
 * {@code correlationId}, {@code timestamp} and, for validation errors, {@code fieldErrors}.
 *
 * <p>{@code @RestControllerAdvice} applies to all controllers of the application. When a
 * controller throws, Spring picks the {@code @ExceptionHandler} method whose parameter type is
 * the closest match to the exception, and writes the returned {@link ProblemDetail} as the
 * response (the HTTP status is taken from it).
 *
 * <p>Logging policy: a business rejection is the system working as designed, so it is a WARN
 * without stack trace. Only an unexpected failure is an ERROR with the full stack trace - and the
 * client never sees those details, just a generic message.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private final ProblemDetailFactory problemDetails;

    public GlobalExceptionHandler(ProblemDetailFactory problemDetails) {
        this.problemDetails = problemDetails;
    }

    /** Our own business errors: status, code and message come from the exception itself. */
    @ExceptionHandler(LedgerPayException.class)
    public ProblemDetail handleLedgerPayException(LedgerPayException ex, HttpServletRequest request) {
        log.warn("Request rejected: errorCode={} status={} detail={}",
                ex.getErrorCode(), ex.getStatus().value(), ex.getMessage());
        return problem(ex.getStatus(), ex.getErrorCode(), humanize(ex.getErrorCode()), ex.getMessage(), request);
    }

    /** {@code @Valid} on a {@code @RequestBody} failed. */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleInvalidBody(MethodArgumentNotValidException ex, HttpServletRequest request) {
        List<FieldErrorDetail> fieldErrors = ex.getBindingResult().getFieldErrors().stream()
                .map(error -> new FieldErrorDetail(error.getField(), error.getDefaultMessage()))
                .toList();
        return validationProblem(fieldErrors, request);
    }

    /** A constraint on a method parameter failed (for example {@code @Min} on a request parameter). */
    @ExceptionHandler(ConstraintViolationException.class)
    public ProblemDetail handleConstraintViolation(ConstraintViolationException ex, HttpServletRequest request) {
        List<FieldErrorDetail> fieldErrors = ex.getConstraintViolations().stream()
                .map(violation -> new FieldErrorDetail(lastPathElement(violation), violation.getMessage()))
                .toList();
        return validationProblem(fieldErrors, request);
    }

    /** The body is missing, is not JSON, or has a value of the wrong type (e.g. a numeric money amount). */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail handleUnreadableBody(HttpMessageNotReadableException ex, HttpServletRequest request) {
        // The parser message can quote the request body, so it is logged at DEBUG only and never returned.
        log.debug("Unreadable request body", ex);
        return problem(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "Malformed request",
                "The request body is missing or is not valid JSON for this endpoint", request);
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ProblemDetail handleMissingHeader(MissingRequestHeaderException ex, HttpServletRequest request) {
        return problem(HttpStatus.BAD_REQUEST, "MISSING_HEADER", "Missing header",
                "Required header '%s' is missing".formatted(ex.getHeaderName()), request);
    }

    /** A path variable or request parameter could not be converted, e.g. {@code /accounts/not-a-uuid}. */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ProblemDetail handleTypeMismatch(MethodArgumentTypeMismatchException ex, HttpServletRequest request) {
        return problem(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", "Invalid parameter",
                "Parameter '%s' has an invalid value".formatted(ex.getName()), request);
    }

    /** Two requests changed the same row; the {@code @Version} check made the second one lose. */
    @ExceptionHandler(OptimisticLockingFailureException.class)
    public ProblemDetail handleOptimisticLock(OptimisticLockingFailureException ex, HttpServletRequest request) {
        log.warn("Optimistic locking conflict on {}", request.getRequestURI());
        return problem(HttpStatus.CONFLICT, "CONCURRENT_MODIFICATION", "Concurrent modification",
                "The resource was changed by another request. Reload it and try again", request);
    }

    /** Logged in, but not allowed (thrown by method security such as {@code @PreAuthorize}). */
    @ExceptionHandler(AccessDeniedException.class)
    public ProblemDetail handleAccessDenied(AccessDeniedException ex, HttpServletRequest request) {
        log.warn("Access denied on {}", request.getRequestURI());
        return problem(HttpStatus.FORBIDDEN, "ACCESS_DENIED", "Access denied",
                "You are not allowed to perform this action", request);
    }

    @ExceptionHandler(AuthenticationException.class)
    public ProblemDetail handleAuthentication(AuthenticationException ex, HttpServletRequest request) {
        return problem(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Authentication required",
                "Authentication is required to access this resource", request);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ProblemDetail handleNoResource(NoResourceFoundException ex, HttpServletRequest request) {
        return problem(HttpStatus.NOT_FOUND, "NOT_FOUND", "Not found", "The requested resource does not exist", request);
    }

    /**
     * Everything else. Many Spring MVC exceptions (wrong HTTP method, unsupported media type...)
     * implement {@link ErrorResponse} and already know their status, so we keep it. Whatever is
     * left is a bug or an outage: HTTP 500 with a generic message.
     */
    @ExceptionHandler(Exception.class)
    public ProblemDetail handleAnythingElse(Exception ex, HttpServletRequest request) {
        if (ex instanceof ErrorResponse errorResponse) {
            HttpStatusCode status = errorResponse.getStatusCode();
            return problem(status, "REQUEST_REJECTED", "Request rejected", errorResponse.getBody().getDetail(), request);
        }
        log.error("Unexpected error on {} {}", request.getMethod(), request.getRequestURI(), ex);
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Internal error",
                "An unexpected error occurred. Quote the correlationId when contacting support", request);
    }

    private ProblemDetail validationProblem(List<FieldErrorDetail> fieldErrors, HttpServletRequest request) {
        ProblemDetail problem = problem(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Validation failed",
                "One or more fields are invalid", request);
        problem.setProperty("fieldErrors", fieldErrors);
        return problem;
    }

    /** The body itself is built by {@link ProblemDetailFactory}, shared with the security error handler. */
    private ProblemDetail problem(HttpStatusCode status, String errorCode, String title, String detail,
                                  HttpServletRequest request) {
        return problemDetails.create(status, errorCode, title, detail, request.getRequestURI());
    }

    /** {@code INSUFFICIENT_FUNDS} becomes {@code Insufficient funds}. */
    private static String humanize(String errorCode) {
        String words = errorCode.replace('_', ' ').toLowerCase(Locale.ROOT);
        return words.substring(0, 1).toUpperCase(Locale.ROOT) + words.substring(1);
    }

    /** A violation path looks like {@code methodName.parameterName}; clients only need the last part. */
    private static String lastPathElement(ConstraintViolation<?> violation) {
        String path = violation.getPropertyPath().toString();
        return path.substring(path.lastIndexOf('.') + 1);
    }
}
