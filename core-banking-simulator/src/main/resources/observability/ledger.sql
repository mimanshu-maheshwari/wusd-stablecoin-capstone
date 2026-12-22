WITH outbox AS (
    SELECT
        count(*) FILTER (WHERE published_at IS NULL) AS backlog,
        coalesce(
            max(extract(EPOCH FROM now() - created_at)) FILTER (
                WHERE published_at IS NULL
            ),
            0
        ) AS oldest,
        count(*) FILTER (WHERE published_at >= now() - INTERVAL '5 minutes')
            AS published
    FROM bank_deposit_outbox
)

SELECT
    'bank_outbox_backlog' AS name,
    backlog::DOUBLE PRECISION AS value
FROM outbox
UNION ALL
SELECT
    'bank_outbox_oldest_age_seconds',
    greatest(oldest, 0)::DOUBLE PRECISION
FROM outbox
UNION ALL
SELECT
    'bank_outbox_published_5m',
    published::DOUBLE PRECISION
FROM outbox
UNION ALL
SELECT
    'bank_deposits_posted_5m',
    count(*)::DOUBLE PRECISION
FROM bank_ledger_entry
WHERE flow = 'MINT' AND posted_at >= now() - INTERVAL '5 minutes'
UNION ALL
SELECT
    'bank_payouts_posted_5m',
    count(*)::DOUBLE PRECISION
FROM bank_ledger_entry
WHERE flow = 'BURN' AND posted_at >= now() - INTERVAL '5 minutes'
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
