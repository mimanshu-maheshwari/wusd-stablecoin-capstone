package com.mm.wusd.bridge.audit;

import java.math.BigInteger;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

public final class AuditModel {

  private AuditModel() {
  }

  public enum Flow {
    MINT,
    BURN,
    SYSTEM
  }

  public enum State {
    PASS,
    PENDING,
    EXCEPTIONS,
    BLOCKED
  }

  public static String hex(
      String value,
      int digits,
      String field) {

    String normalized = Objects.requireNonNull(
        value, field).toLowerCase(Locale.ROOT);

    if (!normalized.matches(
        "0x[0-9a-f]{" + digits + "}")) {
      throw new IllegalArgumentException(
          "Invalid " + field);
    }

    return normalized;
  }

  public static String required(
      String value,
      String field) {

    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(
          "Missing " + field);
    }

    return value;
  }

  public static BigInteger positive(
      BigInteger value) {

    Objects.requireNonNull(value, "amount");

    if (value.signum() <= 0
        || value.bitLength() > 256) {
      throw new IllegalArgumentException(
          "Invalid token amount");
    }

    return value;
  }

  // Independent evidence from the Core Banking ledger.
  public record BankEntry(
      String ledgerEntryId,
      Flow flow,
      String eventKey,
      String wallet,
      String payoutReference,
      BigInteger amountUnits,
      String postingKind,
      String currency,
      Instant postedAt) {

    public BankEntry {
      ledgerEntryId = required(
          ledgerEntryId, "ledgerEntryId");

      Objects.requireNonNull(flow);
      if (flow == Flow.SYSTEM) {
        throw new IllegalArgumentException(
            "SYSTEM is not a ledger flow");
      }

      eventKey = hex(eventKey, 64, "eventKey");
      wallet = hex(wallet, 40, "wallet");

      amountUnits = positive(amountUnits);
      postedAt = Objects.requireNonNull(postedAt);

      if (!"USD".equals(currency)) {
        throw new IllegalArgumentException(
            "Unexpected ledger currency");
      }

      String expectedKind = flow == Flow.MINT
          ? "MINT_BACKING_CREDIT"
          : "BURN_PAYOUT_DEBIT";

      if (!expectedKind.equals(postingKind)) {
        throw new IllegalArgumentException(
            "Incorrect ledger posting kind");
      }

      if (flow == Flow.BURN) {
        payoutReference = hex(
            payoutReference,
            64,
            "payoutReference");
      } else {
        payoutReference = null;
      }
    }
  }

  // Event independently retrieved from canonical Besu logs.
  public record ChainEntry(
      Flow flow,
      String eventKey,
      String wallet,
      String payoutReference,
      BigInteger amountUnits,
      String transactionHash,
      String blockHash,
      long blockNumber,
      long logIndex,
      Instant blockTime) {

    public ChainEntry {
      Objects.requireNonNull(flow);

      if (flow == Flow.SYSTEM) {
        throw new IllegalArgumentException(
            "SYSTEM is not a chain event");
      }

      eventKey = hex(eventKey, 64, "eventKey");
      wallet = hex(wallet, 40, "wallet");

      amountUnits = positive(amountUnits);

      transactionHash = hex(
          transactionHash, 64, "transactionHash");

      blockHash = hex(
          blockHash, 64, "blockHash");

      if (blockNumber < 0 || logIndex < 0) {
        throw new IllegalArgumentException(
            "Invalid log location");
      }

      blockTime = Objects.requireNonNull(
          blockTime);

      if (flow == Flow.BURN) {
        payoutReference = hex(
            payoutReference,
            64,
            "payoutReference");
      } else {
        payoutReference = null;
      }
    }
  }

  public record BankSnapshot(
      String snapshotId,
      Instant closedThrough,
      List<BankEntry> entries) {

    public BankSnapshot {
      snapshotId = required(
          snapshotId, "snapshotId");

      closedThrough = Objects.requireNonNull(
          closedThrough);

      entries = List.copyOf(entries);
    }
  }

  public record ChainSnapshot(
      long chainId,
      String contractAddress,
      long throughBlock,
      String throughHash,
      Instant coverageThrough,
      List<ChainEntry> entries) {

    public ChainSnapshot {
      if (chainId <= 0 || throughBlock < 0) {
        throw new IllegalArgumentException(
            "Invalid chain coverage");
      }

      contractAddress = hex(
          contractAddress, 40, "contract");

      throughHash = hex(
          throughHash, 64, "throughHash");

      coverageThrough = Objects.requireNonNull(
          coverageThrough);

      entries = List.copyOf(entries);
    }
  }

  public record Finding(
      String code,
      Flow flow,
      String eventKey,
      String explanation) {

    public Finding {
      code = required(code, "code");
      flow = Objects.requireNonNull(flow);

      eventKey = required(
          eventKey, "eventKey");

      explanation = required(
          explanation, "explanation");
    }
  }

  public record Report(
      UUID runId,
      Instant cutoff,
      long chainId,
      String contract,
      String bankSnapshotId,
      Long chainThroughBlock,
      String chainThroughHash,
      State state,
      int pendingCount,
      BigInteger bankMintUnits,
      BigInteger chainMintUnits,
      BigInteger bankBurnUnits,
      BigInteger chainBurnUnits,
      List<Finding> findings) {

    public Report {
      runId = Objects.requireNonNull(runId);
      cutoff = Objects.requireNonNull(cutoff);

      if (chainId <= 0 || pendingCount < 0) {
        throw new IllegalArgumentException(
            "Invalid audit report");
      }

      contract = hex(
          contract, 40, "contract");

      state = Objects.requireNonNull(state);
      findings = List.copyOf(findings);

      Objects.requireNonNull(bankMintUnits);
      Objects.requireNonNull(chainMintUnits);
      Objects.requireNonNull(bankBurnUnits);
      Objects.requireNonNull(chainBurnUnits);
    }
  }
}
