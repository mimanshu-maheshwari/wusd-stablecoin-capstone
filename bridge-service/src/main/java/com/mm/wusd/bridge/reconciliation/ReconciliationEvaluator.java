package com.mm.wusd.bridge.reconciliation;

import org.springframework.stereotype.Component;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

import static com.mm.wusd.bridge.reconciliation.ReconciliationModels.*;

@Component
public class ReconciliationEvaluator {

  public Report evaluate(
    Scope scope, DbSnapshot database,
    ChainSnapshot chain
  ) {

    List<Finding> findings = new ArrayList<>();

    BigInteger expectedSupply = database.verifiedMintUnits().subtract(
      database.indexedBurnUnits());

    if (database.scannerHalted()) {
      findings.add(new Finding(
        "SCANNER_HALTED", Severity.CRITICAL, "Scanner running",
        "Scanner halted", "Canonical-chain processing halted"
      ));
    }

    if (database.checkpointHash() == null || !database.checkpointHash().equalsIgnoreCase(
      chain.blockHash())) {

      findings.add(new Finding(
        "CHECKPOINT_MISMATCH", Severity.CRITICAL, database.checkpointHash(),
        chain.blockHash(), "Database and chain disagree on checkpoint"
      ));
    }

    if (expectedSupply.signum() < 0) {
      findings.add(new Finding(
        "NEGATIVE_EXPECTED_SUPPLY", Severity.CRITICAL, "Nonnegative amount",
        expectedSupply.toString(), "Indexed burns exceed verified mints"
      ));
    }

    if (!expectedSupply.equals(chain.totalSupplyUnits())) {

      findings.add(new Finding(
        "SUPPLY_MISMATCH", Severity.CRITICAL, expectedSupply.toString(),
        chain.totalSupplyUnits().toString(),
        "Contract supply differs from bridge journal"
      ));
    }

    BigInteger classifiedBurns = database.acknowledgedPayoutUnits().add(
      database.outstandingPayoutUnits()).add(database.quarantinedBurnUnits());

    if (!classifiedBurns.equals(database.indexedBurnUnits())) {

      findings.add(new Finding(
        "BURN_CLASSIFICATION_MISMATCH", Severity.CRITICAL,
        database.indexedBurnUnits().toString(), classifiedBurns.toString(),
        "Burns are not fully classified into payout states"
      ));
    }

    if (database.unverifiedMintIntents() > 0) {
      findings.add(new Finding(
        "UNVERIFIED_MINT_INTENTS", Severity.WARNING, "0",
        Long.toString(database.unverifiedMintIntents()),
        "Some mint intents have no verification evidence"
      ));
    }

    if (database.missingBankingNotices() > 0) {
      findings.add(new Finding(
        "MISSING_BANKING_NOTICES", Severity.CRITICAL, "0",
        Long.toString(database.missingBankingNotices()),
        "Verified mints lack settlement notices"
      ));
    }

    if (database.burnEventsWithoutObligations() > 0) {
      findings.add(new Finding(
        "MISSING_PAYOUT_OBLIGATIONS", Severity.CRITICAL, "0",
        Long.toString(database.burnEventsWithoutObligations()),
        "Eligible burns lack payout obligations"
      ));
    }

    if (database.payoutCountWithoutBankReceipt() > 0) {
      findings.add(new Finding(
        "ACKED_PAYOUT_WITHOUT_RECEIPT", Severity.CRITICAL, "0",
        Long.toString(database.payoutCountWithoutBankReceipt()),
        "Some acknowledged payouts have no bank receipt ID"
      ));
    }

    if (database.quarantinedBurnUnits().signum() > 0) {
      findings.add(new Finding(
        "QUARANTINED_BURNS", Severity.WARNING, "0",
        database.quarantinedBurnUnits().toString(),
        "Burned tokens await authorized banking resolution"
      ));
    }

    if (database.outstandingPayoutUnits().signum() > 0) {
      findings.add(new Finding(
        "OUTSTANDING_PAYOUTS", Severity.INFO, "0",
        database.outstandingPayoutUnits().toString(),
        "Eligible payouts await confirmed bank settlement"
      ));
    }

    findings.add(new Finding(
      "BANK_EVIDENCE_UNAVAILABLE", Severity.WARNING,
      "Authoritative bank ledger snapshot", "Not connected",
      "Acknowledged payouts are not independently reconciled against Core Banking"
    ));

    Status status;

    if (findings.stream().anyMatch(f -> f.severity() == Severity.CRITICAL)) {

      status = Status.MISMATCH;

    } else if (findings.stream().anyMatch(
      f -> f.severity() == Severity.WARNING)) {

      status = Status.WARNING;

    } else {
      status = Status.MATCH;
    }

    return new Report(scope, chain, database, status, List.copyOf(findings));
  }
}

