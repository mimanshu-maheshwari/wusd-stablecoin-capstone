CREATE TABLE burn_scan_cursor
(
    chain_id         BIGINT      NOT NULL,
    contract_address VARCHAR(42) NOT NULL,

    deployment_block BIGINT      NOT NULL,
    next_block       BIGINT      NOT NULL,

    claimed_by       VARCHAR(128),
    lease_token      BIGINT      NOT NULL DEFAULT 0,
    lease_expires_at TIMESTAMPTZ,

    halted_reason    TEXT,
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now(),

    PRIMARY KEY (chain_id, contract_address),

    CHECK (deployment_block >= 0),
    CHECK (next_block >= deployment_block),
    CHECK (lease_token >= 0)
);

CREATE TABLE burn_indexed_block
(
    chain_id         BIGINT      NOT NULL,
    contract_address VARCHAR(42) NOT NULL,
    block_number     BIGINT      NOT NULL,
    block_hash       VARCHAR(66) NOT NULL,
    parent_hash      VARCHAR(66) NOT NULL,
    indexed_at       TIMESTAMPTZ NOT NULL DEFAULT now(),

    PRIMARY KEY (
                 chain_id,
                 contract_address,
                 block_number
        )
);

CREATE TABLE redemption_authorization
(
    id                     BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,

    chain_id               BIGINT         NOT NULL,
    contract_address       VARCHAR(42)    NOT NULL,

    payout_reference       VARCHAR(66)    NOT NULL,
    wallet_address         VARCHAR(42)    NOT NULL,
    amount_units           NUMERIC(78, 0) NOT NULL,

    -- Opaque bank-issued recipient reference.
    bank_destination_token VARCHAR(256)   NOT NULL,

    status                 VARCHAR(24)    NOT NULL DEFAULT 'AUTHORIZED',

    created_at             TIMESTAMPTZ    NOT NULL DEFAULT now(),

    UNIQUE (
            chain_id,
            contract_address,
            payout_reference
        ),

    CHECK (amount_units > 0),
    CHECK (
        status IN ('AUTHORIZED', 'REVOKED')
        )
);

CREATE TABLE burn_event_inbox
(
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,

    chain_id         BIGINT         NOT NULL,
    contract_address VARCHAR(42)    NOT NULL,

    block_number     BIGINT         NOT NULL,
    block_hash       VARCHAR(66)    NOT NULL,
    transaction_hash VARCHAR(66)    NOT NULL,
    log_index        BIGINT         NOT NULL,

    burn_id          VARCHAR(66)    NOT NULL,
    wallet_address   VARCHAR(42)    NOT NULL,
    payout_reference VARCHAR(66)    NOT NULL,
    amount_units     NUMERIC(78, 0) NOT NULL,

    status           VARCHAR(24)    NOT NULL DEFAULT 'OBSERVED',
    reason           TEXT,

    created_at       TIMESTAMPTZ    NOT NULL DEFAULT now(),

    UNIQUE (
            chain_id,
            contract_address,
            transaction_hash,
            log_index
        ),

    UNIQUE (
            chain_id,
            contract_address,
            burn_id
        ),

    CHECK (amount_units > 0),
    CHECK (
        status IN (
                   'OBSERVED',
                   'QUARANTINED',
                   'ELIGIBLE'
            )
        )
);

CREATE TABLE fiat_payout_obligation
(
    id                     BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,

    burn_event_id          BIGINT         NOT NULL UNIQUE
        REFERENCES burn_event_inbox (id),

    authorization_id       BIGINT         NOT NULL UNIQUE
        REFERENCES redemption_authorization (id),

    payout_id              VARCHAR(256)   NOT NULL UNIQUE,

    bank_destination_token VARCHAR(256)   NOT NULL,
    amount_units           NUMERIC(78, 0) NOT NULL,

    status                 VARCHAR(24)    NOT NULL DEFAULT 'READY',

    claimed_by             VARCHAR(128),
    lease_token            BIGINT         NOT NULL DEFAULT 0,
    lease_expires_at       TIMESTAMPTZ,

    attempt_count          INTEGER        NOT NULL DEFAULT 0,
    next_attempt_at        TIMESTAMPTZ    NOT NULL DEFAULT now(),

    bank_receipt_id        VARCHAR(256),
    acknowledged_at        TIMESTAMPTZ,
    last_error             TEXT,

    created_at             TIMESTAMPTZ    NOT NULL DEFAULT now(),
    updated_at             TIMESTAMPTZ    NOT NULL DEFAULT now(),

    CHECK (amount_units > 0),
    CHECK (lease_token >= 0),
    CHECK (attempt_count >= 0),
    CHECK (
        status IN ('READY', 'CLAIMED', 'ACKED')
        )
);

CREATE INDEX idx_burn_payout_ready
    ON fiat_payout_obligation (
                               next_attempt_at, id
        )
    WHERE status = 'READY';

CREATE INDEX idx_burn_payout_expired
    ON fiat_payout_obligation (
                               lease_expires_at, id
        )
    WHERE status = 'CLAIMED';

CREATE INDEX idx_burn_block_number
    ON burn_event_inbox (
                         chain_id,
                         contract_address,
                         block_number
        );
