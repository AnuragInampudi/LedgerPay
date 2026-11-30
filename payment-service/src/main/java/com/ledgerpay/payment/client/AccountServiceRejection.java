package com.ledgerpay.payment.client;

/**
 * account-service answered with a 4xx: it understood the request and refused it for a business
 * reason. This is a definite outcome. It is never retried and does not count as a failure of
 * account-service - the service is working fine.
 */
public class AccountServiceRejection extends RuntimeException {

    private final int status;
    private final String errorCode;
    private final String detail;

    public AccountServiceRejection(int status, String errorCode, String detail) {
        super(errorCode + ": " + detail);
        this.status = status;
        this.errorCode = errorCode;
        this.detail = detail;
    }

    public int getStatus() {
        return status;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public String getDetail() {
        return detail;
    }
}
