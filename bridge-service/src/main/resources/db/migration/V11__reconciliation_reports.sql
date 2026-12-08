CREATE TABLE reconciliation_run
(
    id                        BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,

    chain_id                  BIGINT      NOT NULL,
    contract_address          VARCHAR(42) NOT NULL,

    checkpoint_block          BIGINT,
    checkpoint_hash           VARCHAR(66),

    db_minted_units           NUMERIC(78, 0),
    db_burned_units           NUMERIC(78, 0),
    db_acked_payout_units     NUMERIC(78, 0),
    db_pending_payout_units   NUMERIC(78, 0),
    db_quarantined_burn_units NUMERIC(78, 0),

    chain_supply_units        NUMERIC(78, 0),

    status                    VARCHAR(24) NOT NULL,
    summary                   TEXT,

    started_at                TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at              TIMESTAMPTZ,

    CONSTRAINT chk_reconciliation_status
        CHECK (
            status IN (
                       'RUNNING',
                       'MATCH',
                       'WARNING',
                       'MISMATCH',
                       'INCOMPLETE',
                       'ERROR'
                ))
);

CREATE TABLE reconciliation_finding
(
    id             BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,

    run_id         BIGINT      NOT NULL
        REFERENCES reconciliation_run (id),

    code           VARCHAR(80) NOT NULL,
    severity       VARCHAR(16) NOT NULL,

    expected_value TEXT,
    actual_value   TEXT,
    description    TEXT        NOT NULL,

    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT chk_finding_severity
        CHECK (severity IN (
                            'INFO',
                            'WARNING',
                            'CRITICAL'
            ))
);

CREATE INDEX idx_reconciliation_run_recent
    ON reconciliation_run (
                           chain_id,
                           contract_address,
                           started_at DESC
        );

CREATE INDEX idx_reconciliation_finding_run
    ON reconciliation_finding (run_id);

CREATE INDEX idx_reconciliation_finding_code
    ON reconciliation_finding (code, created_at DESC);
