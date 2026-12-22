\set ON_ERROR_STOP on

BEGIN TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY;

WITH checks AS (
    SELECT 'mint_operations_not_minted' AS check_name, count(*) AS failures
    FROM mint_operations
    WHERE status <> 'MINTED'

    UNION ALL

    SELECT 'mint_missing_outbox', count(*)
    FROM mint_operations m
    LEFT JOIN mint_outbox o ON o.deposit_id = m.deposit_id
    WHERE o.id IS NULL

    UNION ALL

    SELECT 'outbox_not_verified', count(*)
    FROM mint_outbox
    WHERE status <> 'VERIFIED'

    UNION ALL

    SELECT 'verified_outbox_missing_evidence', count(*)
    FROM mint_outbox o
    LEFT JOIN mint_verification v ON v.outbox_id = o.id
    WHERE o.status = 'VERIFIED' AND v.id IS NULL

    UNION ALL

    SELECT 'mint_intent_verification_mismatch', count(*)
    FROM mint_intent i
    LEFT JOIN mint_verification v ON v.outbox_id = i.outbox_id
    WHERE v.id IS NULL
       OR v.chain_id <> i.chain_id
       OR lower(v.contract_address) <> lower(i.contract_address)
       OR lower(v.deposit_key) <> lower(i.deposit_key)
       OR lower(v.recipient) <> lower(i.recipient)
       OR v.amount_units <> i.amount_units

    UNION ALL

    SELECT 'settlement_notice_unacknowledged', count(*)
    FROM core_banking_settlement_notice
    WHERE status <> 'ACKED'

    UNION ALL

    SELECT 'verified_mint_missing_matching_notice', count(*)
    FROM mint_verification v
    LEFT JOIN core_banking_settlement_notice n ON n.mint_outbox_id = v.outbox_id
    WHERE n.id IS NULL
       OR n.status <> 'ACKED'
       OR lower(n.transaction_hash) <> lower(v.transaction_hash)
       OR n.amount_units <> v.amount_units
       OR lower(n.deposit_key) <> lower(v.deposit_key)
       OR lower(n.recipient) <> lower(v.recipient)
       OR n.chain_id <> v.chain_id
       OR lower(n.contract_address) <> lower(v.contract_address)

    UNION ALL

    SELECT 'reservation_without_verified_mint', count(*)
    FROM signer_nonce_reservation r
    LEFT JOIN mint_verification v ON v.outbox_id = r.outbox_id
    WHERE v.id IS NULL

    UNION ALL

    SELECT 'verified_mint_without_matching_signed_attempt', count(*)
    FROM mint_verification v
    LEFT JOIN signer_nonce_reservation r ON r.outbox_id = v.outbox_id
    LEFT JOIN signed_transaction_attempt a
        ON a.reservation_id = r.id AND lower(a.transaction_hash) = lower(v.transaction_hash)
    WHERE a.id IS NULL

    UNION ALL

    SELECT 'multiple_signed_attempts_require_review', count(*)
    FROM (
        SELECT reservation_id
        FROM signed_transaction_attempt
        GROUP BY reservation_id
        HAVING count(*) > 1
    ) attempts

    UNION ALL

    SELECT 'nonce_reservation_at_or_above_cursor', count(*)
    FROM signer_nonce_reservation r
    LEFT JOIN signer_nonce_cursor c ON c.chain_id = r.chain_id AND c.signer_address = r.signer_address
    WHERE c.next_nonce IS NULL OR c.next_nonce <= r.account_nonce

    UNION ALL

    SELECT 'unresolved_burn_events', count(*)
    FROM burn_event_inbox b
    LEFT JOIN fiat_payout_obligation p ON p.burn_event_id = b.id
    WHERE b.status <> 'ELIGIBLE' OR p.id IS NULL

    UNION ALL

    SELECT 'unacknowledged_payouts', count(*)
    FROM fiat_payout_obligation
    WHERE status <> 'ACKED' OR bank_receipt_id IS NULL

    UNION ALL

    SELECT 'halted_burn_cursors', count(*)
    FROM burn_scan_cursor
    WHERE halted_reason IS NOT NULL

    UNION ALL

    SELECT 'open_audit_cases', count(*)
    FROM wusd_audit_case
    WHERE status = 'OPEN'

    UNION ALL

    SELECT 'unresolved_incidents', count(*)
    FROM wusd_incident
    WHERE state <> 'RESOLVED'

    UNION ALL

    SELECT 'unresolved_remediation_commands', count(*)
    FROM wusd_remediation_command
    WHERE state <> 'ACKNOWLEDGED'
)

SELECT json_object_agg(check_name, failures ORDER BY check_name) AS summary, bool_and(failures = 0) AS ok
FROM checks
\gset

\echo :summary

\if :ok
    \echo BRIDGE_READY_GATE=PASS
\else
    \echo BRIDGE_READY_GATE=BLOCKED
    SELECT 1 / 0;
\endif

COMMIT;
