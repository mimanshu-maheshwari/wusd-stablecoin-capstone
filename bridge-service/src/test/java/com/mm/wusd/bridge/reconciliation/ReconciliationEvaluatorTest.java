package com.mm.wusd.bridge.reconciliation;

import org.junit.jupiter.api.Test;

import java.math.BigInteger;

import static com.mm.wusd.bridge.reconciliation.ReconciliationModels.*;
import static org.junit.jupiter.api.Assertions.*;

class ReconciliationEvaluatorTest {

  private final ReconciliationEvaluator evaluator =
    new ReconciliationEvaluator();

  private static final String HASH = "0x" + "a".repeat(64);

  private static final Scope SCOPE = new Scope(
    1337L,
    "0x2222222222222222222222222222222222222222"
  );

  private static BigInteger units(long tokens) {
    return BigInteger.valueOf(tokens).multiply(BigInteger.valueOf(1_000_000));
  }

  private DbSnapshot snapshot(
    long minted, long burned, long acknowledged,
    long outstanding, long quarantined
  ) {

    return new DbSnapshot(
      101L, HASH, false, units(minted), units(burned), units(acknowledged),
      units(outstanding), units(quarantined), 0L, 0L, 0L, 0L
    );
  }

  private ChainSnapshot chain(long supply) {
    return new ChainSnapshot(100L, HASH, units(supply));
  }

  private boolean hasFinding(Report report, String code) {

    return report.findings().stream().anyMatch(f -> f.code().equals(code));
  }

  @Test
  void matchingSupplyStillRequiresBankEvidence() {

    Report result = evaluator.evaluate(
      SCOPE, snapshot(1000, 250, 100, 150, 0),
      chain(750)
    );

    assertFalse(hasFinding(result, "SUPPLY_MISMATCH"));

    assertFalse(hasFinding(result, "BURN_CLASSIFICATION_MISMATCH"));

    assertTrue(hasFinding(result, "BANK_EVIDENCE_UNAVAILABLE"));

    assertEquals(Status.WARNING, result.status());
  }

  @Test
  void extraOnChainSupplyIsCritical() {

    Report result = evaluator.evaluate(
      SCOPE, snapshot(1000, 250, 100, 150, 0),
      chain(800)
    );

    assertTrue(hasFinding(result, "SUPPLY_MISMATCH"));

    assertEquals(Status.MISMATCH, result.status());
  }

  @Test
  void quarantinedBurnStillReducesSupply() {

    Report result = evaluator.evaluate(
      SCOPE, snapshot(1000, 250, 100, 100, 50),
      chain(750)
    );

    assertFalse(hasFinding(result, "SUPPLY_MISMATCH"));

    assertTrue(hasFinding(result, "QUARANTINED_BURNS"));

    assertEquals(Status.WARNING, result.status());
  }

  @Test
  void unexplainedBurnAmountIsCritical() {

    Report result = evaluator.evaluate(
      SCOPE, snapshot(1000, 250, 100, 100, 0),
      chain(750)
    );

    assertTrue(hasFinding(result, "BURN_CLASSIFICATION_MISMATCH"));

    assertEquals(Status.MISMATCH, result.status());
  }

  @Test
  void missingBankingNoticeIsCritical() {

    DbSnapshot initial = snapshot(1000, 250, 100, 150, 0);

    DbSnapshot broken = new DbSnapshot(
      initial.nextBlock(), initial.checkpointHash(), false,
      initial.verifiedMintUnits(), initial.indexedBurnUnits(),
      initial.acknowledgedPayoutUnits(), initial.outstandingPayoutUnits(),
      initial.quarantinedBurnUnits(), 0L, 1L, 0L, 0L
    );

    Report result = evaluator.evaluate(SCOPE, broken, chain(750));

    assertTrue(hasFinding(result, "MISSING_BANKING_NOTICES"));
  }

  @Test
  void burnLargerThanMintIsCritical() {

    Report result = evaluator.evaluate(
      SCOPE, snapshot(100, 250, 0, 250, 0),
      chain(0)
    );

    assertTrue(hasFinding(result, "NEGATIVE_EXPECTED_SUPPLY"));

    assertEquals(Status.MISMATCH, result.status());
  }
}

