CREATE TABLE mint_intent
(
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    outbox_id        BIGINT         NOT NULL UNIQUE,
    deposit_id       VARCHAR(128)   NOT NULL UNIQUE,
    chain_id         BIGINT         NOT NULL,
    contract_address VARCHAR(42)    NOT NULL,
    deposit_key      VARCHAR(66)    NOT NULL,
    recipient        VARCHAR(42)    NOT NULL,
    amount_units     NUMERIC(78, 0) NOT NULL,
    created_at       TIMESTAMPTZ    NOT NULL DEFAULT now(),

    CONSTRAINT uq_mint_intent_onchain_id
        UNIQUE (
                chain_id,
                contract_address,
                deposit_key
            ),

    CONSTRAINT chk_mint_intent_amount
        CHECK (amount_units > 0),

    CONSTRAINT chk_mint_intent_deposit_key
        CHECK (deposit_key ~ '^0x[0-9a-f]{64}$')
);

CREATE TABLE mint_verification
(
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    outbox_id        BIGINT         NOT NULL UNIQUE,
    transaction_hash VARCHAR(66)    NOT NULL,
    block_hash       VARCHAR(66)    NOT NULL,
    block_number     BIGINT         NOT NULL,
    log_index        BIGINT         NOT NULL,
    chain_id         BIGINT         NOT NULL,
    contract_address VARCHAR(42)    NOT NULL,
    deposit_key      VARCHAR(66)    NOT NULL,
    recipient        VARCHAR(42)    NOT NULL,
    amount_units     NUMERIC(78, 0) NOT NULL,
    verified_at      TIMESTAMPTZ    NOT NULL DEFAULT now(),

    CONSTRAINT uq_mint_verification_tx_log
        UNIQUE (chain_id, transaction_hash, log_index),

    CONSTRAINT uq_mint_verification_deposit
        UNIQUE (chain_id, contract_address, deposit_key),

    CONSTRAINT chk_mint_verification_amount
        CHECK (amount_units > 0)
);

CREATE INDEX idx_mint_intent_deposit
    ON mint_intent (deposit_id);

CREATE INDEX idx_mint_verification_block
    ON mint_verification (chain_id, block_number);


ALTER TABLE mint_outbox
    DROP CONSTRAINT chk_mint_outbox_status;

ALTER TABLE mint_outbox
    ADD CONSTRAINT chk_mint_outbox_status
        CHECK (
            status IN (
                       'READY',
                       'CLAIMED',
                       'DEMO_DONE',
                       'VERIFIED'
                )
            );
