#!/bin/bash
# Creates one database user (= schema) per LedgerPay service inside the FREEPDB1 pluggable DB.
#
# The gvenzl/oracle-free image runs every script in /container-entrypoint-initdb.d exactly once,
# the first time the container starts with an empty data volume. To run it again: scripts/reset-db.
#
# Why a .sh and not a plain .sql (the spec names 01-create-schemas.sql)?
# The passwords must come from environment variables, and SQL*Plus cannot read those by itself.
# The shell expands ${AUTH_DB_PASSWORD} etc. before the text reaches SQL*Plus.
#
# The image may "source" this file instead of executing it, so it must not call "exit" in the shell.

missing=0
for name in AUTH ACCOUNT PAYMENT NOTIFY BATCH; do
  var="${name}_DB_PASSWORD"
  if [ -z "${!var}" ]; then
    echo "ERROR: environment variable ${var} is not set - cannot create schema ${name}" >&2
    missing=1
  fi
done

if [ "$missing" -eq 0 ]; then
sqlplus -s / as sysdba <<SQL
WHENEVER SQLERROR EXIT FAILURE
-- "/ as sysdba" connects to the container root; application users live in the pluggable DB.
ALTER SESSION SET CONTAINER = FREEPDB1;

CREATE USER AUTH    IDENTIFIED BY "${AUTH_DB_PASSWORD}"    DEFAULT TABLESPACE USERS QUOTA UNLIMITED ON USERS;
CREATE USER ACCOUNT IDENTIFIED BY "${ACCOUNT_DB_PASSWORD}" DEFAULT TABLESPACE USERS QUOTA UNLIMITED ON USERS;
CREATE USER PAYMENT IDENTIFIED BY "${PAYMENT_DB_PASSWORD}" DEFAULT TABLESPACE USERS QUOTA UNLIMITED ON USERS;
CREATE USER NOTIFY  IDENTIFIED BY "${NOTIFY_DB_PASSWORD}"  DEFAULT TABLESPACE USERS QUOTA UNLIMITED ON USERS;
CREATE USER BATCH   IDENTIFIED BY "${BATCH_DB_PASSWORD}"   DEFAULT TABLESPACE USERS QUOTA UNLIMITED ON USERS;

-- Least privilege: each service may log in and manage objects in ITS OWN schema only.
GRANT CREATE SESSION, CREATE TABLE, CREATE SEQUENCE, CREATE VIEW, CREATE PROCEDURE TO AUTH;
GRANT CREATE SESSION, CREATE TABLE, CREATE SEQUENCE, CREATE VIEW, CREATE PROCEDURE TO ACCOUNT;
GRANT CREATE SESSION, CREATE TABLE, CREATE SEQUENCE, CREATE VIEW, CREATE PROCEDURE TO PAYMENT;
GRANT CREATE SESSION, CREATE TABLE, CREATE SEQUENCE, CREATE VIEW, CREATE PROCEDURE TO NOTIFY;
GRANT CREATE SESSION, CREATE TABLE, CREATE SEQUENCE, CREATE VIEW, CREATE PROCEDURE TO BATCH;

-- Read-only role for the ledger tables. It is empty for now: an account-service Flyway
-- migration (Phase 5) grants SELECT on ACCOUNTS / JOURNAL_ENTRIES / LEDGER_ENTRIES for batch.
CREATE ROLE ACCOUNT_READER;

EXIT
SQL
fi
