package com.mm.wusd.bridge.reconciliation;

import java.math.BigInteger;
import java.util.List;

public final class ReconciliationModels {

  private ReconciliationModels() {}

  public record Scope(
    long chainId,
    String contract
  ) {}

  public record DbSnapshot(
    long nextBlock,
    String checkpointHash,
    boolean scannerHalted,

    BigInteger verifiedMintUnits,
    BigInteger indexedBurnUnits,

    BigInteger acknowledgedPayoutUnits,
    BigInteger outstandingPayoutUnits,
    BigInteger quarantinedBurnUnits,

    long unverifiedMintIntents,
    long missingBankingNotices,
    long burnEventsWithoutObligations,
    long payoutCountWithoutBankReceipt
  ) {}

  public record ChainSnapshot(
    long blockNumber,
    String blockHash,
    BigInteger totalSupplyUnits
  ) {}

  public enum Severity {
    INFO,
    WARNING,
    CRITICAL
  }

  public enum Status {
    MATCH,
    WARNING,
    MISMATCH,
    INCOMPLETE,
    ERROR
  }

  public record Finding(
    String code,
    Severity severity,
    String expected,
    String actual,
    String description
  ) {}

  public record Report(
    Scope scope,
    ChainSnapshot chain,
    DbSnapshot database,
    Status status,
    List<Finding> findings
  ) {}
}

