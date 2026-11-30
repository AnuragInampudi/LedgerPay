-- Payments. Runs in the PAYMENT schema.
-- A payment is this service's record of an attempt to move money. The money itself lives in
-- account-service; LEDGER_REFERENCE (= the payment's public ID) links the two.

CREATE SEQUENCE PAYMENTS_SEQ START WITH 1 INCREMENT BY 50;

CREATE TABLE PAYMENTS (
    ID                         NUMBER(19)    NOT NULL,
    PUBLIC_ID                  VARCHAR2(36)  NOT NULL,
    PAYER_USER_ID              VARCHAR2(36)  NOT NULL,
    SOURCE_ACCOUNT_ID          VARCHAR2(36)  NOT NULL,
    SOURCE_ACCOUNT_MASKED      VARCHAR2(12)  NOT NULL,
    DESTINATION_ACCOUNT_NUMBER VARCHAR2(12)  NOT NULL,
    AMOUNT                     NUMBER(19,4)  NOT NULL,
    CURRENCY                   VARCHAR2(3)   NOT NULL,
    DESCRIPTION                VARCHAR2(200),
    STATUS                     VARCHAR2(30)  NOT NULL,
    FAILURE_CODE               VARCHAR2(60),
    FAILURE_REASON             VARCHAR2(300),
    LEDGER_REFERENCE           VARCHAR2(64)  NOT NULL,
    ATTEMPTS                   NUMBER(10)    DEFAULT 0 NOT NULL,
    NEXT_VERIFICATION_AT       TIMESTAMP(6),
    CREATED_AT                 TIMESTAMP(6)  NOT NULL,
    UPDATED_AT                 TIMESTAMP(6)  NOT NULL,
    CREATED_BY                 VARCHAR2(64)  NOT NULL,
    VERSION                    NUMBER(10)    DEFAULT 0 NOT NULL,
    CONSTRAINT PK_PAYMENTS PRIMARY KEY (ID),
    CONSTRAINT UK_PAYMENTS_PUBLIC_ID UNIQUE (PUBLIC_ID),
    CONSTRAINT CK_PAYMENTS_STATUS CHECK (STATUS IN ('INITIATED', 'PROCESSING', 'COMPLETED', 'FAILED', 'PENDING_VERIFICATION')),
    CONSTRAINT CK_PAYMENTS_AMOUNT CHECK (AMOUNT > 0)
);
-- "my payments, newest first" and "today's payments of this customer" (daily limit)
CREATE INDEX IX_PAYMENTS_PAYER_CREATED ON PAYMENTS (PAYER_USER_ID, CREATED_AT);
-- the verification job: "pending payments that are due"
CREATE INDEX IX_PAYMENTS_STATUS_NEXT ON PAYMENTS (STATUS, NEXT_VERIFICATION_AT);
