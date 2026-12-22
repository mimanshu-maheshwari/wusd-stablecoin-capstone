BEGIN;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_roles WHERE rolname = 'wusd_observer'
    ) THEN
        CREATE ROLE wusd_observer LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION;
    END IF;
END
$$;

GRANT CONNECT ON DATABASE wusd TO wusd_observer;
GRANT USAGE ON SCHEMA public TO wusd_observer;

REVOKE ALL ON ALL TABLES IN SCHEMA public FROM wusd_observer;
REVOKE ALL ON ALL SEQUENCES IN SCHEMA public FROM wusd_observer;

GRANT SELECT (status, created_at)
ON mint_outbox TO wusd_observer;

GRANT SELECT (verified_at)
ON mint_verification TO wusd_observer;

GRANT SELECT (status, created_at, acknowledged_at)
ON fiat_payout_obligation TO wusd_observer;

GRANT SELECT (status, created_at)
ON burn_event_inbox TO wusd_observer;

GRANT SELECT (halted_reason)
ON burn_scan_cursor TO wusd_observer;

GRANT SELECT (status, created_at)
ON core_banking_settlement_notice TO wusd_observer;

GRANT SELECT (run_id, state, created_at, cutoff_at, pending_count, finding_count)
ON wusd_audit_run TO wusd_observer;

GRANT SELECT (status)
ON wusd_audit_case TO wusd_observer;

GRANT SELECT (state)
ON wusd_incident TO wusd_observer;

GRANT SELECT (state)
ON wusd_remediation_command TO wusd_observer;

COMMIT;
