-- Other LedgerPay services that may ask for a service-to-service token (scope "internal").
-- SECRET_HASH is a BCrypt hash: the secret itself is never stored.

CREATE SEQUENCE SERVICE_CLIENTS_SEQ START WITH 1 INCREMENT BY 50;

CREATE TABLE SERVICE_CLIENTS (
    ID          NUMBER(19)    NOT NULL,
    CLIENT_ID   VARCHAR2(100) NOT NULL,
    SECRET_HASH VARCHAR2(100) NOT NULL,
    SCOPES      VARCHAR2(200) NOT NULL,
    -- Oracle 23ai has a real BOOLEAN column type (older versions needed NUMBER(1) with a CHECK);
    -- Hibernate 7 maps a Java boolean to it when it detects a 23ai database.
    ENABLED     BOOLEAN       DEFAULT TRUE NOT NULL,
    CREATED_AT  TIMESTAMP(6)  NOT NULL,
    CONSTRAINT PK_SERVICE_CLIENTS PRIMARY KEY (ID),
    CONSTRAINT UK_SERVICE_CLIENTS_CLIENT_ID UNIQUE (CLIENT_ID)
);
