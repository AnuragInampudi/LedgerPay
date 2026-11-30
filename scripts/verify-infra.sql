-- Used by verify-infra.sh / verify-infra.ps1: lists which of the five service schemas exist.
SET HEADING OFF FEEDBACK OFF PAGESIZE 0
ALTER SESSION SET CONTAINER = FREEPDB1;
SELECT username FROM dba_users WHERE username IN ('AUTH','ACCOUNT','PAYMENT','NOTIFY','BATCH') ORDER BY username;
EXIT
