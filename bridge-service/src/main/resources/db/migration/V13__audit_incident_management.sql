CREATE TABLE wusd_incident
(
    incident_id UUID         PRIMARY KEY,

    case_id     UUID         NOT NULL UNIQUE
    REFERENCES wusd_audit_case (case_id),

    state       VARCHAR(32)  NOT NULL
    CHECK (
        state IN (
            'OPEN',
            'INVESTIGATING',
            'AWAITING_APPROVAL',
            'APPROVED',
            'EXECUTING',
            'EXECUTION_UNCERTAIN',
            'AWAITING_VERIFICATION',
            'RESOLVED'
        )
    ),

    opened_by   VARCHAR(100) NOT NULL,

    version     BIGINT       NOT NULL DEFAULT 0
    CHECK (version >= 0),

    created_at  TIMESTAMPTZ  NOT NULL
    DEFAULT clock_timestamp(),

    updated_at  TIMESTAMPTZ  NOT NULL
    DEFAULT clock_timestamp());

CREATE TABLE wusd_incident_evidence
(
    evidence_id      UUID         PRIMARY KEY,

    incident_id      UUID         NOT NULL
    REFERENCES wusd_incident (incident_id),

    evidence_type    VARCHAR(40)  NOT NULL
    CHECK (
        evidence_type IN (
            'AUDIT_FINDING',
            'BANK_EVIDENCE',
            'CHAIN_EVIDENCE',
            'INVESTIGATION_NOTE',
            'EXECUTION_RECEIPT'
        )
    ),

    source_reference TEXT         NOT NULL,

    content          TEXT         NOT NULL,

    content_hash     CHAR(64)     NOT NULL,

    collected_by     VARCHAR(100) NOT NULL,

    created_at       TIMESTAMPTZ  NOT NULL
    DEFAULT clock_timestamp());

CREATE INDEX ix_incident_evidence
ON wusd_incident_evidence (
    incident_id,
    created_at
);

CREATE TABLE wusd_remediation_proposal
(
    proposal_id   UUID         PRIMARY KEY,

    incident_id   UUID         NOT NULL
    REFERENCES wusd_incident (incident_id),

    action        VARCHAR(40)  NOT NULL
    CHECK (
        action IN (
            'REPLAY_MINT',
            'REPLAY_PAYOUT',
            'BANK_COMPENSATION',
            'CHAIN_COMPENSATION',
            'NO_FINANCIAL_ACTION'
        )
    ),

    payload       TEXT         NOT NULL,

    proposal_hash CHAR(64)     NOT NULL,

    justification TEXT         NOT NULL,

    proposed_by   VARCHAR(100) NOT NULL,

    created_at    TIMESTAMPTZ  NOT NULL
    DEFAULT clock_timestamp(),

    UNIQUE (incident_id, proposal_id)
);

CREATE TABLE wusd_remediation_decision
(
    proposal_id   UUID         PRIMARY KEY
    REFERENCES wusd_remediation_proposal (proposal_id),

    decision      VARCHAR(10)  NOT NULL
    CHECK (
        decision IN (
            'APPROVED',
            'REJECTED'
        )
    ),

    decided_by    VARCHAR(100) NOT NULL,

    approved_hash CHAR(64)     NOT NULL,

    reason        TEXT         NOT NULL,

    created_at    TIMESTAMPTZ  NOT NULL
    DEFAULT clock_timestamp());

CREATE TABLE wusd_remediation_command
(
    command_id        UUID         PRIMARY KEY,

    incident_id       UUID         NOT NULL UNIQUE
    REFERENCES wusd_incident (incident_id),

    proposal_id       UUID         NOT NULL UNIQUE
    REFERENCES wusd_remediation_proposal (proposal_id),

    idempotency_key   VARCHAR(100) NOT NULL UNIQUE,

    state             VARCHAR(20)  NOT NULL
    CHECK (
        state IN (
            'READY',
            'EXECUTING',
            'UNCERTAIN',
            'ACKNOWLEDGED'
        )
    ),

    lease_owner       UUID,

    lease_until       TIMESTAMPTZ,

    attempt_count     INTEGER      NOT NULL DEFAULT 0
    CHECK (attempt_count >= 0),

    execution_receipt TEXT,

    last_error        TEXT,

    created_at        TIMESTAMPTZ  NOT NULL
    DEFAULT clock_timestamp(),

    updated_at        TIMESTAMPTZ  NOT NULL
    DEFAULT clock_timestamp());

CREATE TABLE wusd_incident_history
(
    incident_id   UUID         NOT NULL
    REFERENCES wusd_incident (incident_id),

    sequence_no   BIGINT       NOT NULL
    CHECK (sequence_no > 0),

    event_type    VARCHAR(40)  NOT NULL,

    actor         VARCHAR(100) NOT NULL,

    event_data    TEXT         NOT NULL,

    previous_hash CHAR(64)     NOT NULL,

    event_hash    CHAR(64)     NOT NULL,

    occurred_at   TIMESTAMPTZ  NOT NULL,

    PRIMARY KEY (
        incident_id,
        sequence_no
    )
);

CREATE INDEX ix_incident_state
ON wusd_incident (state);

CREATE INDEX ix_remediation_command_ready
ON wusd_remediation_command (
    state,
    lease_until
);

CREATE OR REPLACE FUNCTION
reject_incident_history_mutation()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    RAISE EXCEPTION
        'Incident evidence is immutable';
END;
$$;

CREATE TRIGGER trg_incident_history_immutable
BEFORE UPDATE OR DELETE
ON wusd_incident_history
FOR EACH ROW
EXECUTE FUNCTION
reject_incident_history_mutation();

CREATE TRIGGER trg_incident_evidence_immutable
BEFORE UPDATE OR DELETE
ON wusd_incident_evidence
FOR EACH ROW
EXECUTE FUNCTION
reject_incident_history_mutation();

CREATE TRIGGER trg_remediation_proposal_immutable
BEFORE UPDATE OR DELETE
ON wusd_remediation_proposal
FOR EACH ROW
EXECUTE FUNCTION
reject_incident_history_mutation();

CREATE TRIGGER trg_remediation_decision_immutable
BEFORE UPDATE OR DELETE
ON wusd_remediation_decision
FOR EACH ROW
EXECUTE FUNCTION
reject_incident_history_mutation();
