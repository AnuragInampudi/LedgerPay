package com.ledgerpay.common.error;

/** One invalid field in a request, as listed under {@code fieldErrors} in a 400 response. */
public record FieldErrorDetail(String field, String message) {
}
