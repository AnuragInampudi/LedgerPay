-- batch-service reads the ledger directly for reconciliation and statements (a documented
-- trade-off: reading through the REST API would be far too slow for whole-table jobs).
-- It gets SELECT only - it can never change the ledger.
--
-- The BATCH user exists in the real database (infra/oracle/init) but not in the throw-away
-- database of the integration tests, so the grants are skipped when it is absent.
DECLARE
    batch_user_exists NUMBER;
BEGIN
    SELECT COUNT(*) INTO batch_user_exists FROM ALL_USERS WHERE USERNAME = 'BATCH';
    IF batch_user_exists > 0 THEN
        EXECUTE IMMEDIATE 'GRANT SELECT ON ACCOUNTS TO BATCH';
        EXECUTE IMMEDIATE 'GRANT SELECT ON JOURNAL_ENTRIES TO BATCH';
        EXECUTE IMMEDIATE 'GRANT SELECT ON LEDGER_ENTRIES TO BATCH';
    END IF;
END;
/
