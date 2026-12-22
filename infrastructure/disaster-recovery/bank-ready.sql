\set ON_ERROR_STOP on

BEGIN TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY;

WITH ledger_balance AS (
    SELECT coalesce(sum(CASE WHEN flow = 'MINT' THEN amount_units ELSE -amount_units END), 0) AS expected_balance
    FROM bank_ledger_entry
),
checks AS (
    SELECT 'backing_balance_mismatch' AS check_name, count(*) AS failures
    FROM ledger_balance l
    LEFT JOIN bank_backing_balance b ON b.singleton_id = 1
    WHERE b.singleton_id IS NULL OR b.amount_units <> l.expected_balance

    UNION ALL

    SELECT 'ledger_journal_mismatch', count(*)
    FROM bank_ledger_entry l
    LEFT JOIN bank_journal j ON j.ledger_entry_id = l.ledger_entry_id
    WHERE j.ledger_entry_id IS NULL
       OR j.amount_units <> l.amount_units
       OR (
           l.flow = 'MINT'
           AND (j.debit_account <> 'SETTLEMENT_CASH' OR j.credit_account <> 'WUSD_BACKING_LIABILITY')
       )
       OR (
           l.flow = 'BURN'
           AND (j.debit_account <> 'WUSD_BACKING_LIABILITY' OR j.credit_account <> 'SETTLEMENT_CASH')
       )

    UNION ALL

    SELECT 'unpublished_deposits', count(*)
    FROM bank_ledger_entry l
    LEFT JOIN bank_deposit_outbox o ON o.event_id = l.ledger_entry_id
    WHERE l.flow = 'MINT' AND (o.event_id IS NULL OR o.published_at IS NULL)

    UNION ALL

    SELECT 'deposit_without_matching_settlement_notice', count(*)
    FROM bank_ledger_entry l
    LEFT JOIN bank_mint_settlement_notice n ON l.operation_id = 'deposit:' || n.deposit_id
    WHERE l.flow = 'MINT'
      AND (
          n.deposit_id IS NULL
          OR lower(n.deposit_key) <> lower(l.event_key)
          OR lower(n.recipient) <> lower(l.wallet)
          OR n.amount_units <> l.amount_units
      )

    UNION ALL

    SELECT 'payout_authorization_mismatch', count(*)
    FROM bank_ledger_entry l
    LEFT JOIN bank_payout_authorization a ON a.burn_id = l.event_key
    WHERE l.flow = 'BURN'
      AND (
          a.burn_id IS NULL
          OR a.payout_reference <> l.payout_reference
          OR lower(a.wallet) <> lower(l.wallet)
          OR a.amount_units <> l.amount_units
      )
)

SELECT json_object_agg(check_name, failures ORDER BY check_name) AS summary, bool_and(failures = 0) AS ok
FROM checks
\gset

\echo :summary

\if :ok
    \echo BANK_READY_GATE=PASS
\else
    \echo BANK_READY_GATE=BLOCKED
    SELECT 1 / 0;
\endif

COMMIT;
