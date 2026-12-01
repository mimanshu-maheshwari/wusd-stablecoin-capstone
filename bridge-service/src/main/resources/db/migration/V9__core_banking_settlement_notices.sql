CREATE TABLE core_banking_settlement_notice
(
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,

    deposit_id       VARCHAR(128)   NOT NULL,
    mint_outbox_id   BIGINT         NOT NULL,
    transaction_hash VARCHAR(66)    NOT NULL,
    chain_id         BIGINT         NOT NULL,
    contract_address VARCHAR(42)    NOT NULL,
    deposit_key      VARCHAR(66)    NOT NULL,
    recipient        VARCHAR(42)    NOT NULL,
    amount_units     NUMERIC(78, 0) NOT NULL,

    idempotency_key  VARCHAR(200)   NOT NULL,

    status           VARCHAR(24)    NOT NULL DEFAULT 'READY',
    claimed_by       VARCHAR(128),
    lease_token      BIGINT         NOT NULL DEFAULT 0,
    lease_expires_at TIMESTAMPTZ,

    attempt_count    INTEGER        NOT NULL DEFAULT 0,
    next_attempt_at  TIMESTAMPTZ    NOT NULL DEFAULT now(),

    last_error       TEXT,
    acknowledged_at  TIMESTAMPTZ,

    created_at       TIMESTAMPTZ    NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ    NOT NULL DEFAULT now(),

    CONSTRAINT uq_core_notice_deposit
        UNIQUE (deposit_id),

    CONSTRAINT uq_core_notice_outbox
        UNIQUE (mint_outbox_id),

    CONSTRAINT uq_core_notice_key
        UNIQUE (idempotency_key),

    CONSTRAINT fk_core_notice_verification
        FOREIGN KEY (mint_outbox_id)
            REFERENCES mint_verification (outbox_id),

    CONSTRAINT chk_core_notice_status
        CHECK (status IN ('READY', 'CLAIMED', 'ACKED')),

    CONSTRAINT chk_core_notice_claim
        CHECK (
            (status = 'CLAIMED'
                AND claimed_by IS NOT NULL
                AND lease_expires_at IS NOT NULL)
                OR
            (status <> 'CLAIMED'
                AND claimed_by IS NULL
                AND lease_expires_at IS NULL)
            ),

    CONSTRAINT chk_core_notice_amount
        CHECK (amount_units > 0),

    CONSTRAINT chk_core_notice_counters
        CHECK (lease_token >= 0 AND attempt_count >= 0)
);

CREATE INDEX idx_core_notice_ready
    ON core_banking_settlement_notice (
                                       next_attempt_at, id
        )
    WHERE status = 'READY';

CREATE INDEX idx_core_notice_expired
    ON core_banking_settlement_notice (
                                       lease_expires_at, id
        )
    WHERE status = 'CLAIMED';
