-- Transactional outbox: events waiting to be published to JMS.
-- A row is inserted in the SAME transaction as the business change (e.g. the PAYMENTS row turning COMPLETED),
-- so "payment completed" and "event recorded" succeed or fail together. A poller sends the rows to
-- ActiveMQ afterwards.

CREATE SEQUENCE OUTBOX_EVENTS_SEQ START WITH 1 INCREMENT BY 50;

CREATE TABLE OUTBOX_EVENTS (
    ID             NUMBER(19)    NOT NULL,
    EVENT_ID       VARCHAR2(36)  NOT NULL,
    AGGREGATE_TYPE VARCHAR2(50)  NOT NULL,
    AGGREGATE_ID   VARCHAR2(64)  NOT NULL,
    EVENT_TYPE     VARCHAR2(100) NOT NULL,
    DESTINATION    VARCHAR2(100) NOT NULL,
    PAYLOAD        CLOB          NOT NULL,
    CORRELATION_ID VARCHAR2(64),
    STATUS         VARCHAR2(20)  NOT NULL,
    ATTEMPTS       NUMBER(10)    DEFAULT 0 NOT NULL,
    OCCURRED_AT    TIMESTAMP(6)  NOT NULL,
    CREATED_AT     TIMESTAMP(6)  NOT NULL,
    PUBLISHED_AT   TIMESTAMP(6),
    CONSTRAINT PK_OUTBOX_EVENTS PRIMARY KEY (ID),
    CONSTRAINT UK_OUTBOX_EVENTS_EVENT_ID UNIQUE (EVENT_ID),
    CONSTRAINT CK_OUTBOX_EVENTS_STATUS CHECK (STATUS IN ('NEW', 'PUBLISHED', 'FAILED'))
);

-- The poller asks "oldest NEW events first", so this index serves exactly that query.
CREATE INDEX IX_OUTBOX_EVENTS_STATUS_CREATED ON OUTBOX_EVENTS (STATUS, CREATED_AT);
