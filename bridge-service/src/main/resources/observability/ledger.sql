WITH mint AS (
    SELECT
        count(*) FILTER (WHERE status IN ('READY', 'CLAIMED')) AS backlog,
        coalesce(
            max(extract(EPOCH FROM now() - created_at)) FILTER (
                WHERE status IN ('READY', 'CLAIMED')
            ),
            0
        ) AS oldest
    FROM mint_outbox
),

payout AS (
    SELECT
        count(*) FILTER (WHERE status IN ('READY', 'CLAIMED')) AS backlog,
        coalesce(
            max(extract(EPOCH FROM now() - created_at)) FILTER (
                WHERE status IN ('READY', 'CLAIMED')
            ),
            0
        ) AS oldest,
        count(*) FILTER (
            WHERE status = 'ACKED'
            AND acknowledged_at >= now() - INTERVAL '5 minutes'
        ) AS completed
    FROM fiat_payout_obligation
),

burn AS (
    SELECT
        count(*) FILTER (WHERE status = 'OBSERVED') AS observed,
        count(*) FILTER (WHERE status = 'QUARANTINED') AS quarantined,
        coalesce(
            max(extract(EPOCH FROM now() - created_at)) FILTER (
                WHERE status IN ('OBSERVED', 'QUARANTINED')
            ),
            0
        ) AS oldest
    FROM burn_event_inbox
),

notice AS (
    SELECT
        count(*) FILTER (WHERE status IN ('READY', 'CLAIMED')) AS backlog,
        coalesce(
            max(extract(EPOCH FROM now() - created_at)) FILTER (
                WHERE status IN ('READY', 'CLAIMED')
            ),
            0
        ) AS oldest
    FROM core_banking_settlement_notice
),

latest_audit AS (
    SELECT
        state,
        created_at,
        cutoff_at,
        pending_count,
        finding_count
    FROM wusd_audit_run
    ORDER BY created_at DESC, run_id DESC
    LIMIT 1
)

SELECT
    'mint_backlog' AS name,
    backlog::DOUBLE PRECISION AS value
FROM mint
UNION ALL
SELECT
    'mint_oldest_age_seconds',
    greatest(oldest, 0)::DOUBLE PRECISION
FROM mint
UNION ALL
SELECT
    'mint_verified_5m',
    count(*)::DOUBLE PRECISION
FROM mint_verification
WHERE verified_at >= now() - INTERVAL '5 minutes'
UNION ALL
SELECT
    'payout_backlog',
    backlog::DOUBLE PRECISION
FROM payout
UNION ALL
SELECT
    'payout_oldest_age_seconds',
    greatest(oldest, 0)::DOUBLE PRECISION
FROM payout
UNION ALL
SELECT
    'payout_acknowledged_5m',
    completed::DOUBLE PRECISION
FROM payout
UNION ALL
SELECT
    'burn_observed',
    observed::DOUBLE PRECISION
FROM burn
UNION ALL
SELECT
    'burn_quarantined',
    quarantined::DOUBLE PRECISION
FROM burn
UNION ALL
SELECT
    'burn_unresolved_age_seconds',
    greatest(oldest, 0)::DOUBLE PRECISION
FROM burn
UNION ALL
SELECT
    'burn_halted_cursors',
    count(*)::DOUBLE PRECISION
FROM burn_scan_cursor
WHERE halted_reason IS NOT NULL
UNION ALL
SELECT
    'notice_backlog',
    backlog::DOUBLE PRECISION
FROM notice
UNION ALL
SELECT
    'notice_oldest_age_seconds',
    greatest(oldest, 0)::DOUBLE PRECISION
FROM notice
UNION ALL
SELECT
    'audit_latest_pass',
    coalesce(
        (SELECT (state = 'PASS')::INT FROM latest_audit), 0
    )::DOUBLE PRECISION
UNION ALL
SELECT
    'audit_latest_pending',
    coalesce(
        (SELECT (state = 'PENDING')::INT FROM latest_audit), 0
    )::DOUBLE PRECISION
UNION ALL
SELECT
    'audit_latest_exceptions',
    coalesce(
        (SELECT (state = 'EXCEPTIONS')::INT FROM latest_audit), 0
    )::DOUBLE PRECISION
UNION ALL
SELECT
    'audit_latest_blocked',
    coalesce(
        (SELECT (state = 'BLOCKED')::INT FROM latest_audit), 0
    )::DOUBLE PRECISION
UNION ALL
SELECT
    'audit_latest_run_timestamp_seconds',
    coalesce(
        (SELECT extract(EPOCH FROM created_at) FROM latest_audit), 0
    )::DOUBLE PRECISION
UNION ALL
SELECT
    'audit_latest_cutoff_timestamp_seconds',
    coalesce(
        (SELECT extract(EPOCH FROM cutoff_at) FROM latest_audit), 0
    )::DOUBLE PRECISION
UNION ALL
SELECT
    'audit_findings',
    coalesce(
        (SELECT finding_count::DOUBLE PRECISION FROM latest_audit),
        'NaN'::DOUBLE PRECISION
    )
UNION ALL
SELECT
    'audit_pending',
    coalesce(
        (SELECT pending_count::DOUBLE PRECISION FROM latest_audit),
        'NaN'::DOUBLE PRECISION
    )
UNION ALL
SELECT
    'audit_open_cases',
    count(*)::DOUBLE PRECISION
FROM wusd_audit_case
WHERE status = 'OPEN'
UNION ALL
SELECT
    'incident_unresolved',
    count(*)::DOUBLE PRECISION
FROM wusd_incident
WHERE state <> 'RESOLVED'
UNION ALL
SELECT
    'incident_awaiting_approval',
    count(*)::DOUBLE PRECISION
FROM wusd_incident
WHERE state = 'AWAITING_APPROVAL'
UNION ALL
SELECT
    'remediation_uncertain',
    count(*)::DOUBLE PRECISION
FROM wusd_remediation_command
WHERE state = 'UNCERTAIN'
UNION ALL
SELECT
    'db_connections',
    numbackends::DOUBLE PRECISION
FROM pg_stat_database
WHERE datname = current_database()
UNION ALL
SELECT
    'db_deadlocks_since_reset',
    deadlocks::DOUBLE PRECISION
FROM pg_stat_database
WHERE datname = current_database()
UNION ALL
SELECT
    'db_waiting_database_locks',
    count(*)::DOUBLE PRECISION
FROM pg_locks
WHERE NOT granted AND database = (
    SELECT oid FROM pg_database
    WHERE datname = current_database()
);
