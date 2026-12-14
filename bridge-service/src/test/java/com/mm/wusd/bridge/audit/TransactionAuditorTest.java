package com.mm.wusd.bridge.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.mm.wusd.bridge.audit.AuditModel.BankEntry;
import com.mm.wusd.bridge.audit.AuditModel.BankSnapshot;
import com.mm.wusd.bridge.audit.AuditModel.ChainEntry;
import com.mm.wusd.bridge.audit.AuditModel.ChainSnapshot;
import com.mm.wusd.bridge.audit.AuditModel.Flow;
import com.mm.wusd.bridge.audit.AuditModel.Report;
import com.mm.wusd.bridge.audit.AuditModel.State;

class TransactionAuditorTest {

  private static final long CHAIN_ID = 1337L;

  private static final String CONTRACT = "0x" + "a".repeat(40);

  private static final String ALICE = "0x" + "b".repeat(40);
  private static final String BOB = "0x" + "c".repeat(40);

  private static final String PAYOUT_REF = "0x" + "d".repeat(64);

  private static final Instant CUTOFF = Instant.parse("2026-12-15T00:00:00Z");

  private final TransactionAuditor auditor = new TransactionAuditor();

  @Test
  void offsettingMintErrorsMustNotPass() {

    // Bank: 100 + 200 = 300
    BankSnapshot bank = bank(
        mintBank(1, 100_000_000L, ALICE),
        mintBank(2, 200_000_000L, BOB));

    // Chain: 150 + 150 = 300
    ChainSnapshot chain = chain(
        mintChain(1, 150_000_000L, ALICE),
        mintChain(2, 150_000_000L, BOB));

    Report result = run(bank, chain);

    assertEquals(
        result.bankMintUnits(),
        result.chainMintUnits());

    assertEquals(State.EXCEPTIONS, result.state());

    assertEquals(
        2,
        result.findings().stream()
            .filter(f -> f.code().equals(
                "AMOUNT_MISMATCH"))
            .count());

    assertTrue(has(
        result,
        "OFFSETTING_DISCREPANCIES"));
  }

  @Test
  void canonicalMintWithoutBackingIsCritical() {

    Report result = run(
        bank(),
        chain(mintChain(
            1, 100_000_000L, ALICE)));

    assertEquals(State.EXCEPTIONS, result.state());

    assertTrue(has(
        result,
        "MINT_WITHOUT_BANK_BACKING"));
  }

  @Test
  void backingWithoutMintBeforeSlaIsPending() {

    BankEntry recent = new BankEntry(
        "BANK-MINT-RECENT",
        Flow.MINT,
        key(1),
        ALICE,
        null,
        BigInteger.valueOf(100_000_000L),
        "MINT_BACKING_CREDIT",
        "USD",
        CUTOFF.minusSeconds(60));

    Report result = run(
        bank(recent),
        chain());

    assertEquals(State.PENDING, result.state());
    assertEquals(1, result.pendingCount());
    assertTrue(result.findings().isEmpty());
  }

  @Test
  void backingWithoutMintAfterSlaIsException() {

    Report result = run(
        bank(mintBank(
            1, 100_000_000L, ALICE)),
        chain());

    assertEquals(State.EXCEPTIONS, result.state());

    assertTrue(has(
        result, "BACKING_WITHOUT_MINT"));
  }

  @Test
  void burnWithoutPayoutBeforeSlaIsPending() {

    ChainEntry recent = new ChainEntry(
        Flow.BURN,
        key(1),
        ALICE,
        PAYOUT_REF,
        BigInteger.valueOf(50_000_000L),
        key(91),
        key(92),
        100L,
        0L,
        CUTOFF.minusSeconds(60));

    Report result = run(
        bank(),
        chain(recent));

    assertEquals(State.PENDING, result.state());
    assertEquals(1, result.pendingCount());
  }

  @Test
  void burnWithoutPayoutAfterSlaIsException() {

    Report result = run(
        bank(),
        chain(burnChain(
            1, 50_000_000L, ALICE, PAYOUT_REF)));

    assertEquals(State.EXCEPTIONS, result.state());

    assertTrue(has(
        result, "BURN_WITHOUT_PAYOUT"));
  }

  @Test
  void bookedPayoutWithoutBurnIsCritical() {

    Report result = run(
        bank(burnBank(
            1, 50_000_000L, ALICE, PAYOUT_REF)),
        chain());

    assertEquals(State.EXCEPTIONS, result.state());

    assertTrue(has(
        result, "PAYOUT_WITHOUT_BURN"));
  }

  @Test
  void payoutReferenceMismatchIsDetected() {

    Report result = run(
        bank(burnBank(
            1, 50_000_000L, ALICE, PAYOUT_REF)),
        chain(burnChain(
            1,
            50_000_000L,
            ALICE,
            key(99))));

    assertTrue(has(
        result, "PAYOUT_REFERENCE_MISMATCH"));
  }

  @Test
  void equalAmountToWrongWalletDoesNotPass() {

    Report result = run(
        bank(mintBank(
            1, 100_000_000L, ALICE)),
        chain(mintChain(
            1, 100_000_000L, BOB)));

    assertEquals(State.EXCEPTIONS, result.state());
    assertTrue(has(result, "WALLET_MISMATCH"));
  }

  @Test
  void duplicateBankPayoutCannotHideAsSinglePayout() {

    BankEntry first = burnBank(
        1, 50_000_000L, ALICE, PAYOUT_REF);

    BankEntry second = new BankEntry(
        "BANK-DUPLICATE-PAYOUT",
        Flow.BURN,
        key(1),
        ALICE,
        PAYOUT_REF,
        BigInteger.valueOf(50_000_000L),
        "BURN_PAYOUT_DEBIT",
        "USD",
        CUTOFF.minusSeconds(7200));

    Report result = run(
        bank(first, second),
        chain(burnChain(
            1, 50_000_000L, ALICE, PAYOUT_REF)));

    assertEquals(State.EXCEPTIONS, result.state());

    assertTrue(has(
        result, "DUPLICATE_BANK_POSTING"));
  }

  @Test
  void staleBankWatermarkMustNotPass() {

    BankSnapshot stale = new BankSnapshot(
        "STALE-SNAPSHOT",
        CUTOFF.minusSeconds(600),
        List.of());

    assertThrows(
        IllegalStateException.class,
        () -> run(stale, chain()));
  }

  @Test
  void completeAndMatchingEvidencePasses() {

    Report result = run(
        bank(
            mintBank(1, 100_000_000L, ALICE),
            burnBank(
                2, 50_000_000L,
                BOB, PAYOUT_REF)),
        chain(
            mintChain(1, 100_000_000L, ALICE),
            burnChain(
                2, 50_000_000L,
                BOB, PAYOUT_REF)));

    assertEquals(State.PASS, result.state());
    assertEquals(0, result.pendingCount());
    assertTrue(result.findings().isEmpty());
  }

  private Report run(
      BankSnapshot bank,
      ChainSnapshot chain) {

    return auditor.evaluate(
        UUID.randomUUID(),
        CUTOFF,
        CHAIN_ID,
        CONTRACT,
        bank,
        chain,
        Duration.ofMinutes(30),
        Duration.ofHours(1));
  }

  private static BankSnapshot bank(
      BankEntry... entries) {

    return new BankSnapshot(
        "BANK-SNAPSHOT-001",
        CUTOFF.plusSeconds(1),
        List.of(entries));
  }

  private static ChainSnapshot chain(
      ChainEntry... entries) {

    return new ChainSnapshot(
        CHAIN_ID,
        CONTRACT,
        200L,
        key(200),
        CUTOFF.plusSeconds(1),
        List.of(entries));
  }

  private static BankEntry mintBank(
      int id,
      long amount,
      String wallet) {

    return new BankEntry(
        "BANK-MINT-" + id,
        Flow.MINT,
        key(id),
        wallet,
        null,
        BigInteger.valueOf(amount),
        "MINT_BACKING_CREDIT",
        "USD",
        CUTOFF.minusSeconds(7200));
  }

  private static BankEntry burnBank(
      int id,
      long amount,
      String wallet,
      String reference) {

    return new BankEntry(
        "BANK-BURN-" + id,
        Flow.BURN,
        key(id),
        wallet,
        reference,
        BigInteger.valueOf(amount),
        "BURN_PAYOUT_DEBIT",
        "USD",
        CUTOFF.minusSeconds(7200));
  }

  private static ChainEntry mintChain(
      int id,
      long amount,
      String wallet) {

    return new ChainEntry(
        Flow.MINT,
        key(id),
        wallet,
        null,
        BigInteger.valueOf(amount),
        key(id + 100),
        key(id + 200),
        100L + id,
        0L,
        CUTOFF.minusSeconds(7100));
  }

  private static ChainEntry burnChain(
      int id,
      long amount,
      String wallet,
      String reference) {

    return new ChainEntry(
        Flow.BURN,
        key(id),
        wallet,
        reference,
        BigInteger.valueOf(amount),
        key(id + 300),
        key(id + 400),
        100L + id,
        1L,
        CUTOFF.minusSeconds(7200));
  }

  private static String key(int value) {
    return "0x" + "%064x".formatted(value);
  }

  private static boolean has(
      Report report,
      String code) {

    return report.findings().stream()
        .anyMatch(f -> f.code().equals(code));
  }
}
