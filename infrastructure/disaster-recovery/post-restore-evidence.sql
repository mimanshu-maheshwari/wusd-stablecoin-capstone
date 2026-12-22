\set ON_ERROR_STOP on

BEGIN TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY;

WITH expected AS (
    SELECT
        :'chain_id'::BIGINT AS chain_id,
        lower(:'contract') AS contract_address,
        lower(:'signer') AS signer_address,
        :'deployment_block'::BIGINT AS deployment_block,
        :'cutoff'::TIMESTAMPTZ AS cutoff_at,
        :'recovery_started_at'::TIMESTAMPTZ AS recovery_started_at,
        :'audit_run_id'::UUID AS audit_run_id,
        :'audit_block'::BIGINT AS audit_block,
        lower(:'audit_block_hash') AS audit_block_hash
),

latest_audit AS (
    SELECT r.*
    FROM wusd_audit_run r
    JOIN expected e
      ON e.chain_id = r.chain_id
     AND e.contract_address = lower(r.contract_address)
    ORDER BY r.created_at DESC, r.run_id DESC
    LIMIT 1
),

checks AS (
    SELECT 'trusted_signer_cursor_present' AS check_name,
           EXISTS (
               SELECT 1
               FROM signer_nonce_cursor c
               JOIN expected e
                 ON e.chain_id = c.chain_id
                AND e.signer_address = lower(c.signer_address)
               WHERE c.next_nonce >= 0
           ) AS passed

    UNION ALL

    SELECT 'trusted_burn_cursor_present',
           EXISTS (
               SELECT 1
               FROM burn_scan_cursor c
               JOIN expected e
                 ON e.chain_id = c.chain_id
                AND e.contract_address = lower(c.contract_address)
               WHERE c.deployment_block = e.deployment_block
                 AND c.next_block >= e.deployment_block
                 AND c.halted_reason IS NULL
           )

    UNION ALL

    SELECT 'no_verified_mint_without_intent',
           NOT EXISTS (
               SELECT 1
               FROM mint_verification v
               LEFT JOIN mint_intent i ON i.outbox_id = v.outbox_id
               WHERE i.id IS NULL
           )

    UNION ALL

    SELECT 'fresh_exact_independent_audit',
           EXISTS (
               SELECT 1
               FROM latest_audit r
               CROSS JOIN expected e
               WHERE r.run_id = e.audit_run_id
                 AND r.state = 'PASS'
                 AND r.pending_count = 0
                 AND r.finding_count = 0
                 AND r.created_at >= e.recovery_started_at
                 AND r.cutoff_at = e.cutoff_at
                 AND r.bank_snapshot_id IS NOT NULL
                 AND r.chain_through_block = e.audit_block
                 AND lower(r.chain_through_hash) = e.audit_block_hash
                 AND NOT EXISTS (
                     SELECT 1
                     FROM wusd_audit_finding f
                     WHERE f.run_id = r.run_id
                 )
           )
)

SELECT
    json_object_agg(check_name, passed ORDER BY check_name) AS summary,
    bool_and(passed) AS ok
FROM checks
\gset

\echo :summary

\if :ok
    \echo POST_RESTORE_EVIDENCE=PASS
\else
    \echo POST_RESTORE_EVIDENCE=BLOCKED
    SELECT 1 / 0;
\endif

COMMIT;
