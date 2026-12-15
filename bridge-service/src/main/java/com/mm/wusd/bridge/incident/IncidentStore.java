package com.mm.wusd.bridge.incident;

import static com.mm.wusd.bridge.incident.IncidentModel.*;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class IncidentStore {

  private final JdbcTemplate jdbc;

  public IncidentStore(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public void lockAuditCase(UUID caseId) {

    var rows = jdbc.query(
        """
            SELECT case_id
            FROM wusd_audit_case
            WHERE case_id = ?
              AND status = 'OPEN'
            FOR UPDATE
            """,
        (rs, row) -> rs.getObject(
            "case_id",
            UUID.class),
        caseId);

    if (rows.isEmpty()) {

      throw IncidentErrors.conflict(
          "Open audit case required");
    }
  }

  public Incident findByCase(UUID caseId) {

    var rows = jdbc.query(
        """
            SELECT *
            FROM wusd_incident
            WHERE case_id = ?
            """,
        (rs, row) -> readIncident(rs),
        caseId);

    return rows.isEmpty()
        ? null
        : rows.getFirst();
  }

  public void insertIncident(
      UUID incidentId,
      UUID caseId,
      String actor) {

    jdbc.update(
        """
            INSERT INTO wusd_incident (
                incident_id,
                case_id,
                state,
                opened_by
            )
            VALUES (?, ?, 'OPEN', ?)
            """,
        incidentId,
        caseId,
        actor);
  }

  public Incident lockIncident(UUID incidentId) {

    var rows = jdbc.query(
        """
            SELECT *
            FROM wusd_incident
            WHERE incident_id = ?
            FOR UPDATE
            """,
        (rs, row) -> readIncident(rs),
        incidentId);

    if (rows.isEmpty()) {

      throw IncidentErrors.notFound(
          "Incident not found");
    }

    return rows.getFirst();
  }

  public Incident getIncident(UUID incidentId) {

    var rows = jdbc.query(
        """
            SELECT *
            FROM wusd_incident
            WHERE incident_id = ?
            """,
        (rs, row) -> readIncident(rs),
        incidentId);

    if (rows.isEmpty()) {

      throw IncidentErrors.notFound(
          "Incident not found");
    }

    return rows.getFirst();
  }

  public void transition(
      Incident incident,
      State target) {

    int updated = jdbc.update(
        """
            UPDATE wusd_incident
            SET
                state = ?,
                version = version + 1,
                updated_at = clock_timestamp()
            WHERE incident_id = ?
              AND version = ?
            """,
        target.name(),
        incident.incidentId(),
        incident.version());

    if (updated != 1) {

      throw IncidentErrors.conflict(
          "Incident version changed");
    }
  }

  public UUID addEvidence(
      UUID incidentId,
      EvidenceType type,
      String reference,
      String content,
      String actor) {

    UUID evidenceId = UUID.randomUUID();

    String hash = IncidentHashing.evidenceHash(
        incidentId,
        type,
        reference,
        content);

    jdbc.update(
        """
            INSERT INTO wusd_incident_evidence (
                evidence_id,
                incident_id,
                evidence_type,
                source_reference,
                content,
                content_hash,
                collected_by
            )
            VALUES (?, ?, ?, ?, ?, ?, ?)
            """,
        evidenceId,
        incidentId,
        type.name(),
        reference,
        content,
        hash,
        actor);

    return evidenceId;
  }

  public long evidenceCount(UUID incidentId) {

    Long count = jdbc.queryForObject(
        """
            SELECT count(*)
            FROM wusd_incident_evidence
            WHERE incident_id = ?
            """,
        Long.class,
        incidentId);

    return count == null ? 0 : count;
  }

  public void insertProposal(Proposal proposal) {

    jdbc.update(
        """
            INSERT INTO wusd_remediation_proposal (
                proposal_id,
                incident_id,
                action,
                payload,
                proposal_hash,
                justification,
                proposed_by
            )
            VALUES (?, ?, ?, ?, ?, ?, ?)
            """,
        proposal.proposalId(),
        proposal.incidentId(),
        proposal.action().name(),
        proposal.payload(),
        proposal.proposalHash(),
        proposal.justification(),
        proposal.proposedBy());
  }

  public Proposal getProposal(UUID proposalId) {

    List<Proposal> rows = jdbc.query(
        """
            SELECT *
            FROM wusd_remediation_proposal
            WHERE proposal_id = ?
            """,
        (rs, row) -> new Proposal(
            rs.getObject(
                "proposal_id",
                UUID.class),

            rs.getObject(
                "incident_id",
                UUID.class),

            Action.valueOf(
                rs.getString("action")),

            rs.getString("payload"),

            rs.getString("justification"),

            rs.getString("proposal_hash"),

            rs.getString("proposed_by")),
        proposalId);

    if (rows.isEmpty()) {

      throw IncidentErrors.notFound(
          "Proposal not found");
    }

    return rows.getFirst();
  }

  public void insertDecision(
      Proposal proposal,
      boolean approved,
      String actor,
      String reason) {

    jdbc.update(
        """
            INSERT INTO wusd_remediation_decision (
                proposal_id,
                decision,
                decided_by,
                approved_hash,
                reason
            )
            VALUES (?, ?, ?, ?, ?)
            """,
        proposal.proposalId(),

        approved
            ? "APPROVED"
            : "REJECTED",

        actor,

        proposal.proposalHash(),

        reason);
  }

  public UUID createCommand(Proposal proposal) {

    UUID commandId = UUID.randomUUID();

    String idempotencyKey = "wusd-remediation:" + commandId;

    jdbc.update(
        """
            INSERT INTO wusd_remediation_command (
                command_id,
                incident_id,
                proposal_id,
                idempotency_key,
                state
            )
            VALUES (?, ?, ?, ?, 'READY')
            """,
        commandId,
        proposal.incidentId(),
        proposal.proposalId(),
        idempotencyKey);

    return commandId;
  }

  public Command claim(
      UUID incidentId,
      UUID leaseOwner) {

    var rows = jdbc.query(
        """
            UPDATE wusd_remediation_command
            SET
                state = 'EXECUTING',
                lease_owner = ?,
                lease_until =
                    clock_timestamp()
                    + INTERVAL '60 seconds',
                attempt_count = attempt_count + 1,
                updated_at = clock_timestamp()
            WHERE incident_id = ?
              AND (
                  state IN ('READY', 'UNCERTAIN')
                  OR (
                      state = 'EXECUTING'
                      AND lease_until
                          < clock_timestamp()
                  )
              )
            RETURNING
                command_id,
                incident_id,
                proposal_id,
                idempotency_key,
                lease_owner
            """,
        (rs, row) -> new Command(
            rs.getObject(
                "command_id",
                UUID.class),

            rs.getObject(
                "incident_id",
                UUID.class),

            rs.getObject(
                "proposal_id",
                UUID.class),

            rs.getString(
                "idempotency_key"),

            rs.getObject(
                "lease_owner",
                UUID.class),

            null,

            null),
        leaseOwner,
        incidentId);

    if (rows.isEmpty()) {

      throw IncidentErrors.conflict(
          "Command is not claimable");
    }

    Command command = rows.getFirst();

    Proposal proposal = getProposal(command.proposalId());

    String calculated = IncidentHashing.proposalHash(
        proposal.incidentId(),
        proposal.proposalId(),
        proposal.action(),
        proposal.payload(),
        proposal.justification(),
        proposal.proposedBy());

    if (!calculated.equals(
        proposal.proposalHash())) {

      throw new IllegalStateException(
          "Proposal integrity failure");
    }

    Boolean authorized = jdbc.queryForObject(
        """
            SELECT EXISTS (
                SELECT 1
                FROM wusd_remediation_decision
                WHERE proposal_id = ?
                  AND decision = 'APPROVED'
                  AND approved_hash = ?
            )
            """,
        Boolean.class,
        proposal.proposalId(),
        calculated);

    if (!Boolean.TRUE.equals(authorized)) {

      throw IncidentErrors.forbidden(
          "Approved proposal required");
    }

    return new Command(
        command.commandId(),
        command.incidentId(),
        command.proposalId(),
        command.idempotencyKey(),
        command.leaseOwner(),
        proposal.action(),
        proposal.payload());
  }

  public boolean acknowledge(
      Command command,
      String receipt) {

    return jdbc.update(
        """
            UPDATE wusd_remediation_command
            SET
                state = 'ACKNOWLEDGED',
                execution_receipt = ?,
                lease_owner = NULL,
                lease_until = NULL,
                last_error = NULL,
                updated_at = clock_timestamp()
            WHERE command_id = ?
              AND lease_owner = ?
              AND state = 'EXECUTING'
            """,
        receipt,
        command.commandId(),
        command.leaseOwner()) == 1;
  }

  public boolean markUncertain(
      Command command,
      String error) {

    return jdbc.update(
        """
            UPDATE wusd_remediation_command
            SET
                state = 'UNCERTAIN',
                last_error = ?,
                lease_owner = NULL,
                lease_until = NULL,
                updated_at = clock_timestamp()
            WHERE command_id = ?
              AND lease_owner = ?
              AND state = 'EXECUTING'
            """,
        error,
        command.commandId(),
        command.leaseOwner()) == 1;
  }

  public void verifyResolution(
      Incident incident,
      UUID runId) {

    Boolean valid = jdbc.queryForObject(
        """
            SELECT EXISTS (
                SELECT 1
                FROM wusd_audit_case c
                JOIN wusd_audit_run r
                  ON r.chain_id = c.chain_id
                 AND r.contract_address =
                     c.contract_address
                JOIN wusd_remediation_command m
                  ON m.incident_id = ?
                WHERE c.case_id = ?
                  AND r.run_id = ?
                  AND r.state = 'PASS'
                  AND r.finding_count = 0
                  AND r.pending_count = 0
                  AND r.created_at > m.updated_at
                  AND r.cutoff_at > m.updated_at
                  AND r.cutoff_at >= c.last_seen_at
                  AND m.state = 'ACKNOWLEDGED'
            )
            """,
        Boolean.class,
        incident.incidentId(),
        incident.caseId(),
        runId);

    if (!Boolean.TRUE.equals(valid)) {

      throw IncidentErrors.conflict(
          "Fresh independent verification required");
    }
  }

  public void resolveAuditCase(UUID caseId) {

    jdbc.update(
        """
            UPDATE wusd_audit_case
            SET status = 'RESOLVED'
            WHERE case_id = ?
            """,
        caseId);
  }

  public void appendHistory(
      UUID incidentId,
      String eventType,
      String actor,
      String eventData) {

    List<HistoryEvent> previous = jdbc.query(
        """
            SELECT *
            FROM wusd_incident_history
            WHERE incident_id = ?
            ORDER BY sequence_no DESC
            LIMIT 1
            """,
        (rs, row) -> readHistory(rs),
        incidentId);

    long sequence = previous.isEmpty()
        ? 1
        : previous.getFirst()
            .sequenceNo() + 1;

    String previousHash = previous.isEmpty()
        ? IncidentHashing.GENESIS_HASH
        : previous.getFirst()
            .eventHash();

    Instant occurredAt = Instant.now()
        .truncatedTo(
            ChronoUnit.MICROS);

    String eventHash = IncidentHashing.eventHash(
        incidentId,
        sequence,
        eventType,
        actor,
        eventData,
        previousHash,
        occurredAt);

    jdbc.update(
        """
            INSERT INTO wusd_incident_history (
                incident_id,
                sequence_no,
                event_type,
                actor,
                event_data,
                previous_hash,
                event_hash,
                occurred_at
            )
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            """,
        incidentId,
        sequence,
        eventType,
        actor,
        eventData,
        previousHash,
        eventHash,
        occurredAt.atOffset(
            ZoneOffset.UTC));
  }

  public List<HistoryEvent> history(
      UUID incidentId) {

    return jdbc.query(
        """
            SELECT *
            FROM wusd_incident_history
            WHERE incident_id = ?
            ORDER BY sequence_no
            """,
        (rs, row) -> readHistory(rs),
        incidentId);
  }

  private Incident readIncident(
      ResultSet rs) throws SQLException {

    return new Incident(
        rs.getObject(
            "incident_id",
            UUID.class),

        rs.getObject(
            "case_id",
            UUID.class),

        State.valueOf(
            rs.getString("state")),

        rs.getString("opened_by"),

        rs.getLong("version"));
  }

  private HistoryEvent readHistory(
      ResultSet rs) throws SQLException {

    return new HistoryEvent(
        rs.getObject(
            "incident_id",
            UUID.class),

        rs.getLong("sequence_no"),

        rs.getString("event_type"),

        rs.getString("actor"),

        rs.getString("event_data"),

        rs.getString("previous_hash"),

        rs.getString("event_hash"),

        rs.getObject(
            "occurred_at",
            OffsetDateTime.class).toInstant());
  }
}
