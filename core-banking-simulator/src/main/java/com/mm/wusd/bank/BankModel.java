package com.mm.wusd.bank;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class BankModel {

  private BankModel() {
  }

  public enum Flow {
    MINT,
    BURN
  }

  public record DepositRequest(
      String depositId,
      String userId,
      String walletAddress,
      BigDecimal amount,
      String currency) {
  }

  public record DepositResponse(
      String depositId,
      String status,
      String eventKey,
      String amountUnits,
      UUID bankReceiptId) {
  }

  public record PayoutAuthorizationRequest(
      String burnId,
      String payoutReference,
      String wallet,
      BigInteger amountUnits) {
  }

  public record PayoutRequest(
      String burnId,
      String payoutReference,
      String wallet,
      BigInteger amountUnits) {
  }

  public record PayoutResponse(
      String payoutId,
      String status,
      String amountUnits,
      UUID bankReceiptId) {
  }

  public record LedgerEntry(
      UUID ledgerEntryId,
      String operationId,
      Flow flow,
      String eventKey,
      String userId,
      String wallet,
      String payoutReference,
      BigInteger amountUnits,
      String postingKind,
      String currency,
      Instant postedAt) {
  }

  public record AuditEntry(
      String ledgerEntryId,
      String flow,
      String eventKey,
      String wallet,
      String payoutReference,
      String amountUnits,
      String postingKind,
      String currency,
      Instant postedAt) {
  }

  public record SnapshotPage(
      String snapshotId,
      Instant closedThrough,
      long totalEntries,
      String nextCursor,
      List<AuditEntry> entries) {
  }

  public record OutboxItem(
      UUID eventId,
      String kafkaKey,
      String payload,
      UUID leaseOwner) {
  }
}
