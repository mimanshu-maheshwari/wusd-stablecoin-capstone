CREATE TABLE bank_ledger_clock
(
    singleton_id INTEGER PRIMARY KEY
    CHECK (singleton_id = 1),
    closed_through TIMESTAMPTZ NOT NULL
);

INSERT INTO
    bank_ledger_clock (
      singleton_id,
      closed_through
  )
VALUES (
  1,
  '1970-01-01T00:00:00Z'
  );


CREATE TABLE bank_backing_balance
(
  singleton_id INTEGER PRIMARY KEY
  CHECK (singleton_id = 1),

  amount_units NUMERIC(78, 0) NOT NULL
  CHECK (amount_units >= 0)
);

INSERT INTO
  bank_backing_balance (
  singleton_id,
  amount_units
  )
VALUES (1, 0);


CREATE TABLE bank_ledger_entry
(
  sequence_id BIGINT GENERATED ALWAYS AS IDENTITY
  PRIMARY KEY,

  ledger_entry_id  UUID           NOT NULL UNIQUE,

  operation_id     VARCHAR(200)   NOT NULL UNIQUE,

  flow             VARCHAR(8)     NOT NULL
  CHECK (flow IN ('MINT', 'BURN')),

  event_key        VARCHAR(66)    NOT NULL
  CHECK (event_key ~ '^0x[0-9a-f]{64}$'),

  user_id          VARCHAR(200),

  wallet           VARCHAR(42)    NOT NULL
  CHECK (wallet ~ '^0x[0-9a-f]{40}$'),

  payout_reference VARCHAR(66)    CHECK (
  payout_reference IS NULL
  OR payout_reference ~ '^0x[0-9a-f]{64}$'
  ),

  amount_units     NUMERIC(78, 0) NOT NULL
  CHECK (
  amount_units > 0
  AND amount_units
  <= 115792089237316195423570985008687907853269984665640564039457584007913129639935
  ),

  currency         VARCHAR(3)     NOT NULL
  CHECK (currency = 'USD'),

  posting_kind     VARCHAR(32)    NOT NULL,

  posted_at        TIMESTAMPTZ    NOT NULL,

  UNIQUE (flow, event_key),

  CHECK (
  (
  flow = 'MINT'
  AND posting_kind = 'MINT_BACKING_CREDIT'
  AND user_id IS NOT NULL
  AND payout_reference IS NULL
  )
  OR
  (
  flow = 'BURN'
  AND posting_kind = 'BURN_PAYOUT_DEBIT'
  AND payout_reference IS NOT NULL
  )
  )
);

CREATE INDEX bank_ledger_posted_at_idx
ON bank_ledger_entry (
posted_at,
sequence_id
);


CREATE TABLE bank_journal
(
  ledger_entry_id UUID           PRIMARY KEY
  REFERENCES bank_ledger_entry (ledger_entry_id),

  debit_account   VARCHAR(40)    NOT NULL,

  credit_account  VARCHAR(40)    NOT NULL,

  amount_units    NUMERIC(78, 0) NOT NULL
  CHECK (amount_units > 0),

  CHECK (
  debit_account <> credit_account
  ),

  CHECK (
  (
  debit_account = 'SETTLEMENT_CASH'
  AND credit_account = 'WUSD_BACKING_LIABILITY'
  )
  OR
  (
  debit_account = 'WUSD_BACKING_LIABILITY'
  AND credit_account = 'SETTLEMENT_CASH'
  )
  )
);


CREATE TABLE bank_payout_authorization
(
  burn_id          VARCHAR(66)    PRIMARY KEY,

  payout_reference VARCHAR(66)    NOT NULL,

  wallet           VARCHAR(42)    NOT NULL,

  amount_units     NUMERIC(78, 0) NOT NULL
  CHECK (amount_units > 0),

  created_at       TIMESTAMPTZ    NOT NULL
  DEFAULT clock_timestamp(),

  UNIQUE (payout_reference)
);


CREATE TABLE bank_deposit_outbox
(
  event_id     UUID         PRIMARY KEY
  REFERENCES bank_ledger_entry (ledger_entry_id),

  kafka_key    VARCHAR(200) NOT NULL,

  payload      TEXT         NOT NULL,

  created_at   TIMESTAMPTZ  NOT NULL
  DEFAULT clock_timestamp(),

  published_at TIMESTAMPTZ,

  lease_owner  UUID,

  lease_until  TIMESTAMPTZ,

  attempts     INTEGER      NOT NULL DEFAULT 0
  CHECK (attempts >= 0));

CREATE INDEX bank_outbox_pending_idx
ON bank_deposit_outbox (created_at)
WHERE published_at IS NULL;


CREATE TABLE bank_audit_snapshot
(
  snapshot_id    UUID        PRIMARY KEY,

  cutoff_at      TIMESTAMPTZ NOT NULL,

  closed_through TIMESTAMPTZ NOT NULL,

  total_entries  BIGINT      NOT NULL
  CHECK (total_entries >= 0),

  created_at     TIMESTAMPTZ NOT NULL
  DEFAULT clock_timestamp());


CREATE TABLE bank_audit_snapshot_entry
(
  snapshot_id     UUID   NOT NULL
  REFERENCES bank_audit_snapshot (snapshot_id),

  position        BIGINT NOT NULL,

  ledger_entry_id UUID   NOT NULL
  REFERENCES bank_ledger_entry (ledger_entry_id),

  PRIMARY KEY (snapshot_id, position),

  UNIQUE (snapshot_id, ledger_entry_id)
);


CREATE OR REPLACE FUNCTION
reject_bank_evidence_mutation()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
RAISE EXCEPTION
'Bank ledger evidence is immutable';
END;
$$;


CREATE TRIGGER bank_ledger_immutable
BEFORE UPDATE OR DELETE
ON bank_ledger_entry
FOR EACH ROW
EXECUTE FUNCTION reject_bank_evidence_mutation();


CREATE TRIGGER bank_journal_immutable
BEFORE UPDATE OR DELETE
ON bank_journal
FOR EACH ROW
EXECUTE FUNCTION reject_bank_evidence_mutation();


CREATE TRIGGER bank_authorization_immutable
BEFORE UPDATE OR DELETE
ON bank_payout_authorization
FOR EACH ROW
EXECUTE FUNCTION reject_bank_evidence_mutation();


CREATE TRIGGER bank_snapshot_immutable
BEFORE UPDATE OR DELETE
ON bank_audit_snapshot
FOR EACH ROW
EXECUTE FUNCTION reject_bank_evidence_mutation();


CREATE TRIGGER bank_snapshot_entry_immutable
BEFORE UPDATE OR DELETE
ON bank_audit_snapshot_entry
FOR EACH ROW
EXECUTE FUNCTION reject_bank_evidence_mutation();
