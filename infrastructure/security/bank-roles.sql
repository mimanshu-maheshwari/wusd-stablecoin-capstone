BEGIN;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'bank_migrator') THEN
        CREATE ROLE bank_migrator LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'bank_runtime') THEN
        CREATE ROLE bank_runtime LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE;
    END IF;
END
$$;

REVOKE CREATE ON SCHEMA public FROM PUBLIC;

GRANT USAGE, CREATE ON SCHEMA public TO bank_migrator;
GRANT USAGE ON SCHEMA public TO bank_runtime;

DO $$
DECLARE
    object_record RECORD;
BEGIN
    FOR object_record IN
        SELECT tablename FROM pg_tables WHERE schemaname = 'public'
    LOOP
        EXECUTE format('ALTER TABLE public.%I OWNER TO bank_migrator', object_record.tablename);
    END LOOP;
END
$$;

ALTER FUNCTION reject_bank_evidence_mutation() OWNER TO bank_migrator;

REVOKE ALL ON ALL TABLES IN SCHEMA public FROM bank_runtime;
REVOKE ALL ON ALL SEQUENCES IN SCHEMA public FROM bank_runtime;

GRANT SELECT, INSERT ON bank_ledger_entry, bank_journal, bank_payout_authorization, bank_deposit_outbox TO bank_runtime;
GRANT SELECT, INSERT ON bank_audit_snapshot, bank_audit_snapshot_entry, bank_mint_settlement_notice TO bank_runtime;

GRANT SELECT ON bank_ledger_clock, bank_backing_balance TO bank_runtime;

GRANT UPDATE (closed_through) ON bank_ledger_clock TO bank_runtime;
GRANT UPDATE (amount_units) ON bank_backing_balance TO bank_runtime;

GRANT UPDATE (published_at, lease_owner, lease_until, attempts) ON bank_deposit_outbox TO bank_runtime;

GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO bank_runtime;

COMMIT;
