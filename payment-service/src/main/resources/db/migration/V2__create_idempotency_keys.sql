-- One row per Idempotency-Key a customer has used. The UNIQUE constraint on (USER_ID, KEY) is the
-- lock: of two requests with the same key, only one can insert the row; the other one learns
-- from the violation that the key is already taken.

CREATE SEQUENCE IDEMPOTENCY_KEYS_SEQ START WITH 1 INCREMENT BY 50;

CREATE TABLE IDEMPOTENCY_KEYS (
    ID              NUMBER(19)    NOT NULL,
    IDEMPOTENCY_KEY VARCHAR2(36)  NOT NULL,
    USER_ID         VARCHAR2(36)  NOT NULL,
    -- SHA-256 of the canonical request: tells a true retry from a different request reusing the key
    REQUEST_HASH    VARCHAR2(64)  NOT NULL,
    STATUS          VARCHAR2(20)  NOT NULL,
    RESPONSE_STATUS NUMBER(3),
    RESPONSE_BODY   CLOB,
    PAYMENT_ID      VARCHAR2(36),
    CREATED_AT      TIMESTAMP(6)  NOT NULL,
    EXPIRES_AT      TIMESTAMP(6)  NOT NULL,
    CONSTRAINT PK_IDEMPOTENCY_KEYS PRIMARY KEY (ID),
    CONSTRAINT UK_IDEMPOTENCY_USER_KEY UNIQUE (USER_ID, IDEMPOTENCY_KEY),
    CONSTRAINT CK_IDEMPOTENCY_STATUS CHECK (STATUS IN ('IN_PROGRESS', 'COMPLETED'))
);
-- the hourly cleanup deletes by expiry
CREATE INDEX IX_IDEMPOTENCY_EXPIRES ON IDEMPOTENCY_KEYS (EXPIRES_AT);
