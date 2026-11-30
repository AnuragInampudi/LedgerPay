-- notification-service. Runs in the NOTIFY schema.

CREATE SEQUENCE NOTIFICATIONS_SEQ START WITH 1 INCREMENT BY 50;

-- History of what was sent (or could not be sent) to whom. The recipient is stored MASKED:
-- the history is shown to people and does not need the full address.
CREATE TABLE NOTIFICATIONS (
    ID               NUMBER(19)     NOT NULL,
    EVENT_ID         VARCHAR2(36)   NOT NULL,
    USER_ID          VARCHAR2(36)   NOT NULL,
    CHANNEL          VARCHAR2(20)   NOT NULL,
    TEMPLATE         VARCHAR2(50)   NOT NULL,
    RECIPIENT_MASKED VARCHAR2(320)  NOT NULL,
    SUBJECT          VARCHAR2(200)  NOT NULL,
    STATUS           VARCHAR2(20)   NOT NULL,
    ERROR            VARCHAR2(500),
    CREATED_AT       TIMESTAMP(6)   NOT NULL,
    CONSTRAINT PK_NOTIFICATIONS PRIMARY KEY (ID),
    CONSTRAINT CK_NOTIFICATIONS_CHANNEL CHECK (CHANNEL IN ('EMAIL')),
    CONSTRAINT CK_NOTIFICATIONS_STATUS CHECK (STATUS IN ('SENT', 'FAILED'))
);
CREATE INDEX IX_NOTIFICATIONS_USER_CREATED ON NOTIFICATIONS (USER_ID, CREATED_AT);
CREATE INDEX IX_NOTIFICATIONS_STATUS ON NOTIFICATIONS (STATUS, CREATED_AT);

-- The idempotent consumer: one row per event that was handled. The PRIMARY KEY on EVENT_ID is
-- the guarantee - the same event can be recorded as processed only once, whatever the broker
-- delivers and however many consumers run.
CREATE TABLE PROCESSED_MESSAGES (
    EVENT_ID     VARCHAR2(36)  NOT NULL,
    CONSUMER     VARCHAR2(100) NOT NULL,
    PROCESSED_AT TIMESTAMP(6)  NOT NULL,
    CONSTRAINT PK_PROCESSED_MESSAGES PRIMARY KEY (EVENT_ID)
);

-- This service keeps its own copy of the contact details, filled from UserRegistered events,
-- so it never has to call auth-service when an e-mail must go out.
CREATE TABLE USER_CONTACTS (
    USER_ID    VARCHAR2(36)  NOT NULL,
    EMAIL      VARCHAR2(320) NOT NULL,
    FULL_NAME  VARCHAR2(200) NOT NULL,
    UPDATED_AT TIMESTAMP(6)  NOT NULL,
    CONSTRAINT PK_USER_CONTACTS PRIMARY KEY (USER_ID)
);
