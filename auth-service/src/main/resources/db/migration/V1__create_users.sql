-- Users and their roles. Runs in the AUTH schema (the user the service connects as).
--
-- Conventions used in every LedgerPay schema (spec 7.2):
--   * numeric primary key from a sequence; INCREMENT BY 50 matches Hibernate's allocationSize = 50
--     (Hibernate fetches one sequence value and hands out 50 IDs from it in memory)
--   * PUBLIC_ID is the UUID shown to the outside world; the numeric ID never leaves the service
--   * TIMESTAMP(6) columns hold UTC
--   * VERSION is the optimistic-locking counter (@Version)

CREATE SEQUENCE USERS_SEQ START WITH 1 INCREMENT BY 50;

CREATE TABLE USERS (
    ID                 NUMBER(19)        NOT NULL,
    PUBLIC_ID          VARCHAR2(36)      NOT NULL,
    EMAIL              VARCHAR2(320)     NOT NULL,
    PASSWORD_HASH      VARCHAR2(100)     NOT NULL,
    FULL_NAME          VARCHAR2(200)     NOT NULL,
    STATUS             VARCHAR2(20)      NOT NULL,
    FAILED_LOGIN_COUNT NUMBER(10)        DEFAULT 0 NOT NULL,
    LOCKED_UNTIL       TIMESTAMP(6),
    CREATED_AT         TIMESTAMP(6)      NOT NULL,
    UPDATED_AT         TIMESTAMP(6)      NOT NULL,
    CREATED_BY         VARCHAR2(64)      NOT NULL,
    VERSION            NUMBER(10)        DEFAULT 0 NOT NULL,
    CONSTRAINT PK_USERS PRIMARY KEY (ID),
    CONSTRAINT UK_USERS_PUBLIC_ID UNIQUE (PUBLIC_ID),
    -- the database, not only the Java code, guarantees one account per e-mail (stored lower-case)
    CONSTRAINT UK_USERS_EMAIL UNIQUE (EMAIL),
    CONSTRAINT CK_USERS_STATUS CHECK (STATUS IN ('ACTIVE', 'LOCKED', 'DISABLED')),
    CONSTRAINT CK_USERS_FAILED_LOGINS CHECK (FAILED_LOGIN_COUNT >= 0)
);

CREATE TABLE USER_ROLES (
    USER_ID NUMBER(19)   NOT NULL,
    ROLE    VARCHAR2(20) NOT NULL,
    CONSTRAINT PK_USER_ROLES PRIMARY KEY (USER_ID, ROLE),
    CONSTRAINT FK_USER_ROLES_USER FOREIGN KEY (USER_ID) REFERENCES USERS (ID),
    CONSTRAINT CK_USER_ROLES_ROLE CHECK (ROLE IN ('CUSTOMER', 'ADMIN'))
);
-- No extra index on USER_ROLES.USER_ID: it is the leading column of the primary key index.
