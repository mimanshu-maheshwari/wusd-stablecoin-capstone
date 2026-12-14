package com.mm.wusd.bridge.audit;

import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import com.mm.wusd.bridge.audit.AuditModel.BankEntry;
import com.mm.wusd.bridge.audit.AuditModel.BankSnapshot;
import com.mm.wusd.bridge.audit.AuditModel.ChainEntry;
import com.mm.wusd.bridge.audit.AuditModel.ChainSnapshot;
import com.mm.wusd.bridge.audit.AuditModel.Finding;
import com.mm.wusd.bridge.audit.AuditModel.Flow;
import com.mm.wusd.bridge.audit.AuditModel.Report;
import com.mm.wusd.bridge.audit.AuditModel.State;

import org.springframework.stereotype.Component;

@Component
public final class TransactionAuditor {

  public Report evaluate(
      UUID runId,
      Instant cutoff,
      long expectedChainId,
      String expectedContract,
      BankSnapshot bank,
      ChainSnapshot chain,
      Duration mintSla,
      Duration burnSla) {

    if (mintSla.isNegative()
        || burnSla.isNegative()) {
      throw new IllegalArgumentException(
          "Negative settlement SLA");
    }

    if (bank.closedThrough().isBefore(cutoff)) {
      throw new IllegalStateException(
          "Bank ledger watermark is behind cutoff");
    }

    if (chain.coverageThrough().isBefore(cutoff)) {
      throw new IllegalStateException(
          "Chain coverage is behind cutoff");
    }

    String contract = AuditModel.hex(
        expectedContract, 40, "contract");

    if (chain.chainId() != expectedChainId
        || !contract.equals(chain.contractAddress())) {
      throw new IllegalStateException(
          "Audit deployment identity mismatch");
    }

    Map<Key, List<BankEntry>> bankByKey = new HashMap<>();

    Map<Key, List<ChainEntry>> chainByKey = new HashMap<>();

    BigInteger bankMint = BigInteger.ZERO;
    BigInteger bankBurn = BigInteger.ZERO;
    BigInteger chainMint = BigInteger.ZERO;
    BigInteger chainBurn = BigInteger.ZERO;

    for (BankEntry entry : bank.entries()) {

      if (entry.postedAt().isAfter(cutoff)) {
        throw new IllegalStateException(
            "Bank entry is after cutoff");
      }

      Key key = new Key(
          entry.flow(), entry.eventKey());

      bankByKey.computeIfAbsent(
          key, ignored -> new ArrayList<>()).add(entry);

      if (entry.flow() == Flow.MINT) {
        bankMint = bankMint.add(
            entry.amountUnits());
      } else {
        bankBurn = bankBurn.add(
            entry.amountUnits());
      }
    }

    for (ChainEntry entry : chain.entries()) {

      if (entry.blockTime().isAfter(cutoff)
          || entry.blockNumber() > chain.throughBlock()) {
        throw new IllegalStateException(
            "Chain event outside audited coverage");
      }

      Key key = new Key(
          entry.flow(), entry.eventKey());

      chainByKey.computeIfAbsent(
          key, ignored -> new ArrayList<>()).add(entry);

      if (entry.flow() == Flow.MINT) {
        chainMint = chainMint.add(
            entry.amountUnits());
      } else {
        chainBurn = chainBurn.add(
            entry.amountUnits());
      }
    }

    List<Finding> findings = new ArrayList<>();

    // Reusing one bank posting ID for different records is invalid.
    Set<String> seenLedgerIds = new HashSet<>();

    for (BankEntry entry : bank.entries()) {
      if (!seenLedgerIds.add(entry.ledgerEntryId())) {
        findings.add(new Finding(
            "BANK_LEDGER_ID_REUSED",
            entry.flow(),
            entry.eventKey(),
            "Ledger entry ID occurs more than once"));
      }
    }

    // A single chain log location cannot identify two events.
    Set<String> seenLogLocations = new HashSet<>();

    for (ChainEntry entry : chain.entries()) {

      String location = entry.transactionHash()
          + ":" + entry.logIndex();

      if (!seenLogLocations.add(location)) {
        findings.add(new Finding(
            "CHAIN_LOG_REUSED",
            entry.flow(),
            entry.eventKey(),
            "Transaction/log location occurs twice"));
      }
    }

    Set<Key> allKeys = new TreeSet<>();

    allKeys.addAll(bankByKey.keySet());
    allKeys.addAll(chainByKey.keySet());

    int pending = 0;

    for (Key key : allKeys) {

      List<BankEntry> bankEntries = bankByKey.getOrDefault(
          key, List.of());

      List<ChainEntry> chainEntries = chainByKey.getOrDefault(
          key, List.of());

      if (bankEntries.size() > 1) {
        findings.add(new Finding(
            "DUPLICATE_BANK_POSTING",
            key.flow(),
            key.eventKey(),
            "Multiple booked postings for one event"));
      }

      if (chainEntries.size() > 1) {
        findings.add(new Finding(
            "DUPLICATE_CHAIN_EVENT",
            key.flow(),
            key.eventKey(),
            "Multiple canonical logs for one event"));
      }

      // Never choose an arbitrary record from duplicates.
      if (bankEntries.size() > 1
          || chainEntries.size() > 1) {
        continue;
      }

      BankEntry bankEntry = bankEntries.isEmpty()
          ? null
          : bankEntries.getFirst();

      ChainEntry chainEntry = chainEntries.isEmpty()
          ? null
          : chainEntries.getFirst();

      if (bankEntry == null) {

        if (key.flow() == Flow.MINT) {

          findings.add(new Finding(
              "MINT_WITHOUT_BANK_BACKING",
              Flow.MINT,
              key.eventKey(),
              "Canonical mint has no booked backing"));

        } else if (mature(
            chainEntry.blockTime(),
            cutoff,
            burnSla)) {

          findings.add(new Finding(
              "BURN_WITHOUT_PAYOUT",
              Flow.BURN,
              key.eventKey(),
              "Burn has no booked payout after SLA"));

        } else {
          pending++;
        }

        continue;
      }

      if (chainEntry == null) {

        if (key.flow() == Flow.BURN) {

          findings.add(new Finding(
              "PAYOUT_WITHOUT_BURN",
              Flow.BURN,
              key.eventKey(),
              "Booked payout has no canonical burn"));

        } else if (mature(
            bankEntry.postedAt(),
            cutoff,
            mintSla)) {

          findings.add(new Finding(
              "BACKING_WITHOUT_MINT",
              Flow.MINT,
              key.eventKey(),
              "Booked backing has no mint after SLA"));

        } else {
          pending++;
        }

        continue;
      }

      // Compare exact integer amount, not rounded decimals.
      if (!bankEntry.amountUnits().equals(
          chainEntry.amountUnits())) {

        findings.add(new Finding(
            "AMOUNT_MISMATCH",
            key.flow(),
            key.eventKey(),
            "Bank units="
                + bankEntry.amountUnits()
                + ", chain units="
                + chainEntry.amountUnits()));
      }

      if (!bankEntry.wallet().equals(
          chainEntry.wallet())) {

        findings.add(new Finding(
            "WALLET_MISMATCH",
            key.flow(),
            key.eventKey(),
            "Bank and chain wallet bindings differ"));
      }

      if (key.flow() == Flow.BURN
          && !bankEntry.payoutReference().equals(
              chainEntry.payoutReference())) {

        findings.add(new Finding(
            "PAYOUT_REFERENCE_MISMATCH",
            Flow.BURN,
            key.eventKey(),
            "Bank payout authorization differs"));
      }
    }

    detectOffsetting(
        Flow.MINT,
        bankMint,
        chainMint,
        findings);

    detectOffsetting(
        Flow.BURN,
        bankBurn,
        chainBurn,
        findings);

    State state;

    if (!findings.isEmpty()) {
      state = State.EXCEPTIONS;
    } else if (pending > 0) {
      state = State.PENDING;
    } else {
      state = State.PASS;
    }

    return new Report(
        runId,
        cutoff,
        expectedChainId,
        contract,
        bank.snapshotId(),
        chain.throughBlock(),
        chain.throughHash(),
        state,
        pending,
        bankMint,
        chainMint,
        bankBurn,
        chainBurn,
        findings);
  }

  private static boolean mature(
      Instant eventTime,
      Instant cutoff,
      Duration sla) {

    return !eventTime.plus(sla).isAfter(cutoff);
  }

  private static void detectOffsetting(
      Flow flow,
      BigInteger bankTotal,
      BigInteger chainTotal,
      List<Finding> findings) {

    if (!bankTotal.equals(chainTotal)) {
      return;
    }

    long amountMismatches = findings.stream()
        .filter(f -> f.flow() == flow)
        .filter(f -> f.code().equals(
            "AMOUNT_MISMATCH"))
        .count();

    if (amountMismatches >= 2) {
      findings.add(new Finding(
          "OFFSETTING_DISCREPANCIES",
          flow,
          "__AGGREGATE__",
          "Aggregate totals match despite "
              + amountMismatches
              + " individual amount mismatches"));
    }
  }

  private record Key(
      Flow flow,
      String eventKey)
      implements Comparable<Key> {

    @Override
    public int compareTo(Key other) {

      int byFlow = flow.compareTo(
          other.flow());

      if (byFlow != 0) {
        return byFlow;
      }

      return eventKey.compareTo(
          other.eventKey());
    }
  }
}
