package com.mm.wusd.bridge.incident;

import static com.mm.wusd.bridge.incident.IncidentModel.*;
import static com.mm.wusd.bridge.incident.IncidentIdentity.*;

import java.util.Objects;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class IncidentService {

  private final IncidentStore store;

  private final TransactionTemplate transactions;

  public IncidentService(IncidentStore store, PlatformTransactionManager manager) {
    this.store = store;
    this.transactions = new TransactionTemplate(manager);
  }

  public Incident open(
      UUID caseId,
      Actor actor) {

    requireRole(actor, Role.MAKER);

    Objects.requireNonNull(caseId);

    return transactions.execute(status -> {

      store.lockAuditCase(caseId);

      Incident existing = store.findByCase(caseId);

      if (existing != null) {

        return existing;
      }

      UUID incidentId = UUID.randomUUID();

      store.insertIncident(
          incidentId,
          caseId,
          actor.id());

      store.lockIncident(incidentId);

      store.appendHistory(
          incidentId,
          "OPENED",
          actor.id(),
          caseId.toString());

      return store.getIncident(incidentId);
    });
  }

  public Incident investigate(
      UUID incidentId,
      Actor actor) {

    requireRole(actor, Role.MAKER);

    return transactions.execute(status -> {

      Incident incident = store.lockIncident(incidentId);

      requireState(
          incident,
          State.OPEN);

      store.transition(
          incident,
          State.INVESTIGATING);

      store.appendHistory(
          incidentId,
          "INVESTIGATION_STARTED",
          actor.id(),
          "");

      return store.getIncident(incidentId);
    });
  }

  public UUID addEvidence(
      UUID incidentId,
      EvidenceRequest request,
      Actor actor) {

    requireRole(actor, Role.MAKER);

    Objects.requireNonNull(
        request.evidenceType());

    String reference = IncidentErrors.requireText(
        request.sourceReference(),
        2000);

    String content = IncidentErrors.requireText(
        request.content(),
        100000);

    return transactions.execute(status -> {

      Incident incident = store.lockIncident(incidentId);

      requireState(
          incident,
          State.INVESTIGATING);

      UUID evidenceId = store.addEvidence(
          incidentId,
          request.evidenceType(),
          reference,
          content,
          actor.id());

      String hash = IncidentHashing.evidenceHash(
          incidentId,
          request.evidenceType(),
          reference,
          content);

      store.appendHistory(
          incidentId,
          "EVIDENCE_ADDED",
          actor.id(),
          evidenceId + ":" + hash);

      return evidenceId;
    });
  }

  public Proposal propose(
      UUID incidentId,
      ProposalRequest request,
      Actor actor) {

    requireRole(actor, Role.MAKER);

    Objects.requireNonNull(request.action());

    String payload = IncidentErrors.requireText(
        request.payload(),
        10000);

    String justification = IncidentErrors.requireText(
        request.justification(),
        10000);

    return transactions.execute(status -> {

      Incident incident = store.lockIncident(incidentId);

      requireState(
          incident,
          State.INVESTIGATING);

      if (store.evidenceCount(incidentId) == 0) {

        throw IncidentErrors.conflict(
            "Investigation evidence required");
      }

      UUID proposalId = UUID.randomUUID();

      String hash = IncidentHashing.proposalHash(
          incidentId,
          proposalId,
          request.action(),
          payload,
          justification,
          actor.id());

      Proposal proposal = new Proposal(
          proposalId,
          incidentId,
          request.action(),
          payload,
          justification,
          hash,
          actor.id());

      store.insertProposal(proposal);

      store.transition(
          incident,
          State.AWAITING_APPROVAL);

      store.appendHistory(
          incidentId,
          "REMEDIATION_PROPOSED",
          actor.id(),
          proposalId + ":" + hash);

      return proposal;
    });
  }

  public Incident decide(
      UUID incidentId,
      DecisionRequest request,
      Actor actor) {

    requireRole(actor, Role.CHECKER);

    String reason = IncidentErrors.requireText(
        request.reason(),
        10000);

    return transactions.execute(status -> {

      Incident incident = store.lockIncident(incidentId);

      requireState(
          incident,
          State.AWAITING_APPROVAL);

      Proposal proposal = store.getProposal(
          request.proposalId());

      if (!incidentId.equals(
          proposal.incidentId())) {

        throw IncidentErrors.conflict(
            "Proposal belongs to another incident");
      }

      requireDifferentActor(
          proposal.proposedBy(),
          actor);

      String calculated = IncidentHashing.proposalHash(
          proposal.incidentId(),
          proposal.proposalId(),
          proposal.action(),
          proposal.payload(),
          proposal.justification(),
          proposal.proposedBy());

      if (!calculated.equals(
          proposal.proposalHash())
          || !calculated.equals(
              request.proposalHash())) {

        throw IncidentErrors.conflict(
            "Proposal hash mismatch");
      }

      store.insertDecision(
          proposal,
          request.approved(),
          actor.id(),
          reason);

      if (request.approved()) {

        UUID commandId = store.createCommand(proposal);

        store.transition(
            incident,
            State.APPROVED);

        store.appendHistory(
            incidentId,
            "REMEDIATION_APPROVED",
            actor.id(),
            proposal.proposalId()
                + ":"
                + calculated
                + ":"
                + commandId);

      } else {

        store.transition(
            incident,
            State.INVESTIGATING);

        store.appendHistory(
            incidentId,
            "REMEDIATION_REJECTED",
            actor.id(),
            proposal.proposalId()
                + ":"
                + calculated);
      }

      return store.getIncident(incidentId);
    });
  }

  public Incident resolve(
      UUID incidentId,
      ResolutionRequest request,
      Actor actor) {

    requireRole(actor, Role.VERIFIER);

    String reason = IncidentErrors.requireText(
        request.reason(),
        10000);

    Objects.requireNonNull(
        request.verificationRunId());

    return transactions.execute(status -> {

      Incident incident = store.lockIncident(incidentId);

      requireState(
          incident,
          State.AWAITING_VERIFICATION);

      store.lockAuditCase(
          incident.caseId());

      store.verifyResolution(
          incident,
          request.verificationRunId());

      store.resolveAuditCase(
          incident.caseId());

      store.transition(
          incident,
          State.RESOLVED);

      store.appendHistory(
          incidentId,
          "RESOLVED",
          actor.id(),
          request.verificationRunId()
              + ":"
              + reason);

      return store.getIncident(incidentId);
    });
  }

  private void requireState(
      Incident incident,
      State expected) {

    if (incident.state() != expected) {

      throw IncidentErrors.conflict(
          "Expected state "
              + expected
              + ", actual state "
              + incident.state());
    }
  }
}
