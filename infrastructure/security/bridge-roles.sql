BEGIN;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'wusd_migrator') THEN
        CREATE ROLE wusd_migrator LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'wusd_runtime') THEN
        CREATE ROLE wusd_runtime LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'wusd_audit_writer') THEN
        CREATE ROLE wusd_audit_writer LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE;
    END IF;
END
$$;

REVOKE CREATE ON SCHEMA public FROM public;

GRANT USAGE, CREATE ON SCHEMA public TO wusd_migrator;
GRANT USAGE ON SCHEMA public TO wusd_runtime, wusd_audit_writer;

DO $$
DECLARE
    object_record RECORD;
BEGIN
    FOR object_record IN
        SELECT tablename FROM pg_tables WHERE schemaname = 'public'
    LOOP
        EXECUTE format('ALTER TABLE public.%I OWNER TO wusd_migrator', object_record.tablename);
    END LOOP;

    FOR object_record IN
        SELECT p.oid::regprocedure AS signature
        FROM pg_proc p
        JOIN pg_namespace n ON n.oid = p.pronamespace
        WHERE n.nspname = 'public'
          AND p.proname IN ('reject_incident_history_mutation', 'prevent_deposit_identity_change')
    LOOP
        EXECUTE format('ALTER FUNCTION %s OWNER TO wusd_migrator', object_record.signature);
    END LOOP;
END
$$;

REVOKE ALL ON ALL TABLES IN SCHEMA public FROM wusd_runtime, wusd_audit_writer;
REVOKE ALL ON ALL SEQUENCES IN SCHEMA public FROM wusd_runtime,
wusd_audit_writer;

GRANT SELECT,
INSERT ON mint_operations,
kafka_inbox,
mint_outbox,
signer_nonce_reservation,
signed_transaction_attempt TO wusd_runtime;
GRANT SELECT,
INSERT ON mint_intent,
mint_verification,
core_banking_settlement_notice TO wusd_runtime;
GRANT SELECT,
INSERT ON burn_scan_cursor,
burn_indexed_block,
burn_event_inbox,
fiat_payout_obligation TO wusd_runtime;

GRANT SELECT ON signer_nonce_cursor, redemption_authorization TO wusd_runtime;

GRANT UPDATE (
    status, status_version, updated_at
) ON mint_operations TO wusd_runtime;
GRANT UPDATE (
    status,
    claimed_by,
    lease_token,
    lease_expires_at,
    attempt_count,
    completed_at,
    updated_at
) ON mint_outbox TO wusd_runtime;

GRANT UPDATE (next_nonce, updated_at) ON signer_nonce_cursor TO wusd_runtime;
GRANT UPDATE (status, updated_at) ON signer_nonce_reservation TO wusd_runtime;
GRANT UPDATE (status) ON signed_transaction_attempt TO wusd_runtime;

GRANT UPDATE (
    status,
    claimed_by,
    lease_token,
    lease_expires_at,
    attempt_count,
    acknowledged_at,
    next_attempt_at,
    last_error,
    updated_at
)
ON core_banking_settlement_notice TO wusd_runtime;

GRANT UPDATE (
    claimed_by,
    lease_token,
    lease_expires_at,
    next_block,
    halted_reason,
    updated_at
) ON burn_scan_cursor TO wusd_runtime;
GRANT UPDATE (status, reason) ON burn_event_inbox TO wusd_runtime;

GRANT UPDATE (
    status,
    claimed_by,
    lease_token,
    lease_expires_at,
    attempt_count,
    bank_receipt_id,
    acknowledged_at,
    next_attempt_at,
    last_error,
    updated_at
)
ON fiat_payout_obligation TO wusd_runtime;

-- PostgreSQL requires an UPDATE privilege for SELECT FOR UPDATE.
-- Existing repositories use this lock on these two tables.
GRANT UPDATE (created_at) ON mint_intent TO wusd_runtime;
GRANT UPDATE (status) ON redemption_authorization TO wusd_runtime;

-- Protect the immutable intent even though row-lock privilege is needed.
DROP TRIGGER IF EXISTS trg_security_mint_intent_immutable ON mint_intent;

CREATE TRIGGER trg_security_mint_intent_immutable
BEFORE UPDATE OR DELETE ON mint_intent
FOR EACH ROW EXECUTE FUNCTION reject_incident_history_mutation();

GRANT SELECT ON wusd_audit_run,
wusd_audit_finding,
wusd_audit_case TO wusd_runtime;
GRANT UPDATE (status) ON wusd_audit_case TO wusd_runtime;

GRANT SELECT,
INSERT ON wusd_incident,
wusd_incident_evidence,
wusd_incident_history TO wusd_runtime;
GRANT SELECT,
INSERT ON wusd_remediation_proposal,
wusd_remediation_decision,
wusd_remediation_command TO wusd_runtime;

GRANT UPDATE (state, version, updated_at) ON wusd_incident TO wusd_runtime;

GRANT UPDATE (
    state,
    lease_owner,
    lease_until,
    attempt_count,
    execution_receipt,
    last_error,
    updated_at
)
ON wusd_remediation_command TO wusd_runtime;

GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO wusd_runtime;

GRANT SELECT,
INSERT ON wusd_audit_run,
wusd_audit_finding,
wusd_audit_case TO wusd_audit_writer;

GRANT UPDATE (
    last_run, last_seen_at, seen_count, status
) ON wusd_audit_case TO wusd_audit_writer;

COMMIT;
