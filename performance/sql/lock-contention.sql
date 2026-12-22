\pset pager off
\set ON_ERROR_STOP on

SELECT now() AS sampled_at;

SELECT a.pid AS waiting_pid,
       a.application_name AS waiting_application,
       now() - a.query_start AS waiting_duration,
       a.wait_event_type,
       a.wait_event,
       blocker.pid AS blocking_pid,
       blocker.application_name AS blocking_application,
       now() - blocker.xact_start AS blocking_transaction_age,
       left(a.query, 300) AS waiting_query,
       left(blocker.query, 300) AS blocking_query
FROM pg_stat_activity a
CROSS JOIN LATERAL unnest(pg_blocking_pids(a.pid)) AS b(pid)
JOIN pg_stat_activity blocker ON blocker.pid = b.pid
WHERE a.datname = current_database()
ORDER BY waiting_duration DESC;

SELECT pid, application_name, state, now() - xact_start AS transaction_age,
       wait_event_type, wait_event, left(query, 300) AS query
FROM pg_stat_activity
WHERE datname = current_database()
  AND xact_start IS NOT NULL
  AND pid <> pg_backend_pid()
ORDER BY xact_start;

SELECT locktype, mode, granted, count(*) AS lock_count
FROM pg_locks
GROUP BY locktype, mode, granted
ORDER BY granted, lock_count DESC;
