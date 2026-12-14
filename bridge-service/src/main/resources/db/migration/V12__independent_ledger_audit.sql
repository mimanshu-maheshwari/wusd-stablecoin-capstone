-- Lesson 16: additive, read-only financial auditing.
-- No existing settlement or accounting tables are modified.

CREATE TABLE wusd_audit_run
(
    run_id              UUID           PRIMARY KEY,
    cutoff_at           TIMESTAMPTZ    NOT NULL,
    chain_id            BIGINT         NOT NULL CHECK (chain_id > 0),
    contract_address    VARCHAR(42)    NOT NULL,

    bank_snapshot_id    TEXT,
    chain_through_block BIGINT,
    chain_through_hash  VARCHAR(66),

    state               VARCHAR(20)    NOT NULL
    CHECK (
        state IN
        ('PASS', 'PENDING', 'EXCEPTIONS', 'BLOCKED')
    ),

    pending_count       INTEGER        NOT NULL DEFAULT 0 CHECK (pending_count >= 0),

    bank_mint_units     NUMERIC(78, 0) NOT NULL DEFAULT 0,
    chain_mint_units    NUMERIC(78, 0) NOT NULL DEFAULT 0,
    bank_burn_units     NUMERIC(78, 0) NOT NULL DEFAULT 0,
    chain_burn_units    NUMERIC(78, 0) NOT NULL DEFAULT 0,

    finding_count       INTEGER        NOT NULL DEFAULT 0 CHECK (finding_count >= 0),

    created_at          TIMESTAMPTZ    NOT NULL DEFAULT now());

CREATE INDEX ix_wusd_audit_run_cutoff
ON wusd_audit_run (
    chain_id,
    contract_address,
    cutoff_at DESC
);

-- Immutable observations belonging to a particular audit run.
CREATE TABLE wusd_audit_finding
(
    run_id      UUID         NOT NULL REFERENCES wusd_audit_run (run_id),

    ordinal     INTEGER      NOT NULL CHECK (ordinal >= 0),

    flow        VARCHAR(10)  NOT NULL CHECK (flow IN ('MINT', 'BURN', 'SYSTEM')),

    event_key   VARCHAR(100) NOT NULL,
    code        VARCHAR(80)  NOT NULL,
    explanation TEXT         NOT NULL,

    observed_at TIMESTAMPTZ  NOT NULL DEFAULT now(),

    PRIMARY KEY (run_id, ordinal)
);

CREATE INDEX ix_wusd_audit_finding_key
ON wusd_audit_finding (flow, event_key, code);

-- Persistent operational cases spanning multiple audit runs.
CREATE TABLE wusd_audit_case
(
    case_id          UUID         PRIMARY KEY,

    chain_id         BIGINT       NOT NULL,
    contract_address VARCHAR(42)  NOT NULL,

    flow             VARCHAR(10)  NOT NULL CHECK (flow IN ('MINT', 'BURN', 'SYSTEM')),

    event_key        VARCHAR(100) NOT NULL,
    code             VARCHAR(80)  NOT NULL,

    first_run        UUID         NOT NULL REFERENCES wusd_audit_run (run_id),

    last_run         UUID         NOT NULL REFERENCES wusd_audit_run (run_id),

    first_seen_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    last_seen_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),

    seen_count       BIGINT       NOT NULL DEFAULT 1 CHECK (seen_count > 0),

    status           VARCHAR(20)  NOT NULL DEFAULT 'OPEN' CHECK (
        status IN ('OPEN', 'RESOLVED')
    ),

    UNIQUE (
        chain_id,
        contract_address,
        flow,
        event_key,
        code
    )
);

CREATE INDEX ix_wusd_audit_case_open
ON wusd_audit_case (last_seen_at DESC)
WHERE status = 'OPEN';
