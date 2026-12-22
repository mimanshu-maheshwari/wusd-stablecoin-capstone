CREATE TABLE bank_mint_settlement_notice
(
    deposit_id       VARCHAR(160)   PRIMARY KEY,
    idempotency_key  VARCHAR(200)   NOT NULL UNIQUE,
    chain_id         BIGINT         NOT NULL CHECK (chain_id > 0),
    contract_address VARCHAR(42)    NOT NULL,
    transaction_hash VARCHAR(66)    NOT NULL,
    deposit_key      VARCHAR(66)    NOT NULL,
    recipient        VARCHAR(42)    NOT NULL,
    amount_units     NUMERIC(78, 0) NOT NULL CHECK (amount_units > 0),
    acknowledged_at  TIMESTAMPTZ    NOT NULL DEFAULT clock_timestamp(),

    UNIQUE (chain_id, transaction_hash)
);

CREATE TRIGGER bank_mint_notice_immutable
BEFORE UPDATE OR DELETE ON bank_mint_settlement_notice
FOR EACH ROW
EXECUTE FUNCTION reject_bank_evidence_mutation();
