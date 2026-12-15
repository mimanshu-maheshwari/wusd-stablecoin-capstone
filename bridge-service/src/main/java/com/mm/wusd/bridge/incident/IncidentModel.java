package com.mm.wusd.bridge.incident;

import java.time.Instant;
import java.util.UUID;

public final class IncidentModel {

  private IncidentModel() {
  }

  public enum State {
    OPEN,
    INVESTIGATING,
    AWAITING_APPROVAL,
    APPROVED,
    EXECUTING,
    EXECUTION_UNCERTAIN,
    AWAITING_VERIFICATION,
    RESOLVED
  }

  public enum Role {
    MAKER,
    CHECKER,
    EXECUTOR,
    VERIFIER
  }

  public enum Action {
    REPLAY_MINT,
    REPLAY_PAYOUT,
    BANK_COMPENSATION,
    CHAIN_COMPENSATION,
    NO_FINANCIAL_ACTION
  }

  public enum EvidenceType {
    AUDIT_FINDING,
    BANK_EVIDENCE,
    CHAIN_EVIDENCE,
    INVESTIGATION_NOTE,
    EXECUTION_RECEIPT
  }

  public record Actor(
      String id,
      Role role) {
  }

  public record Incident(
      UUID incidentId,
      UUID caseId,
      State state,
      String openedBy,
      long version) {
  }

  public record OpenRequest(UUID caseId) {
  }

  public record EvidenceRequest(
      EvidenceType evidenceType,
      String sourceReference,
      String content) {
  }

  public record ProposalRequest(
      Action action,
      String payload,
      String justification) {
  }

  public record DecisionRequest(
      UUID proposalId,
      String proposalHash,
      boolean approved,
      String reason) {
  }

  public record ResolutionRequest(
      UUID verificationRunId,
      String reason) {
  }

  public record Proposal(
      UUID proposalId,
      UUID incidentId,
      Action action,
      String payload,
      String justification,
      String proposalHash,
      String proposedBy) {
  }

  public record Command(
      UUID commandId,
      UUID incidentId,
      UUID proposalId,
      String idempotencyKey,
      UUID leaseOwner,
      Action action,
      String payload) {
  }

  public record ExecutionReceipt(String receipt) {
  }

  public record HistoryEvent(
      UUID incidentId,
      long sequenceNo,
      String eventType,
      String actor,
      String eventData,
      String previousHash,
      String eventHash,
      Instant occurredAt) {
  }
}
