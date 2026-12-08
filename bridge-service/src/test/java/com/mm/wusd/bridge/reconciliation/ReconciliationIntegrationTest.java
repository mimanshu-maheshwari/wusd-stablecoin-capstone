
package com.mm.wusd.bridge.reconciliation;

import com.mm.wusd.bridge.besu.WusdAbi;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.math.BigInteger;
import java.util.UUID;

import static com.mm.wusd.bridge.reconciliation.ReconciliationModels.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(properties = {
    "spring.kafka.listener.auto-startup=false",
    "spring.kafka.admin.auto-create=false",
    "wusd.outbox.worker.enabled=false",
    "wusd.core-banking.notifier.enabled=false",
    "wusd.burn.indexer.enabled=false",
    "wusd.burn.payout.enabled=false",
    "wusd.reconciliation.run-once=false"
})
class ReconciliationIntegrationTest {

  static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17")
      .withDatabaseName("reconciliation_it")
      .withUsername("test")
      .withPassword("test");

  static {
    POSTGRES.start();
  }

  private static final String CONTRACT = "0x2222222222222222222222222222222222222222";
  private static final String WALLET = "0x1111111111111111111111111111111111111111";
  private static final String HASH = "0x" + "a".repeat(64);
  private static final String PARENT = "0x" + "b".repeat(64);
  private static final Scope SCOPE = new Scope(1337L, CONTRACT);

  @DynamicPropertySource
  static void properties(
      DynamicPropertyRegistry registry) {

    registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);

    registry.add("spring.datasource.username", POSTGRES::getUsername);

    registry.add("spring.datasource.password", POSTGRES::getPassword);
  }

  @Autowired
  JdbcTemplate jdbc;

  @Autowired
  ReconciliationSnapshotRepository snapshots;

  @Autowired
  ReconciliationEvaluator evaluator;

  @Autowired
  ReconciliationReportRepository reports;

  @BeforeEach
  void clean() {

    jdbc.update("DELETE FROM reconciliation_finding");
    jdbc.update("DELETE FROM reconciliation_run");

    jdbc.update("DELETE FROM fiat_payout_obligation");
    jdbc.update("DELETE FROM burn_event_inbox");
    jdbc.update("DELETE FROM redemption_authorization");
    jdbc.update("DELETE FROM burn_indexed_block");
    jdbc.update("DELETE FROM burn_scan_cursor");

    jdbc.update("DELETE FROM core_banking_settlement_notice");
    jdbc.update("DELETE FROM mint_verification");
    jdbc.update("DELETE FROM mint_intent");
  }

  private static BigInteger usd(long tokens) {
    return BigInteger.valueOf(tokens).multiply(BigInteger.valueOf(1_000_000));
  }

  private void checkpoint() {

    jdbc.update(
        """
            INSERT INTO burn_scan_cursor (
                chain_id,
                contract_address,
                deployment_block,
                next_block
            )
            VALUES (1337, ?, 100, 101)
            """, CONTRACT);

    jdbc.update(
        """
            INSERT INTO burn_indexed_block (
                chain_id,
                contract_address,
                block_number,
                block_hash,
                parent_hash
            )
            VALUES (1337, ?, 100, ?, ?)
            """, CONTRACT, HASH, PARENT);
  }

  private void verifiedMint(String depositId, long outboxId, long amount) {

    String key = WusdAbi.depositKey(depositId);

    jdbc.update(
        """
            INSERT INTO mint_intent (
                outbox_id,
                deposit_id,
                chain_id,
                contract_address,
                deposit_key,
                recipient,
                amount_units
            )
            VALUES (?, ?, 1337, ?, ?, ?, ?)
            """, outboxId, depositId, CONTRACT, key, WALLET, usd(amount));

    jdbc.update(
        """
            INSERT INTO mint_verification (
                outbox_id,
                transaction_hash,
                block_hash,
                block_number,
                log_index,
                chain_id,
                contract_address,
                deposit_key,
                recipient,
                amount_units
            )
            VALUES (?, ?, ?, 100, 0, 1337, ?, ?, ?, ?)
            """, outboxId, "0x" + "c".repeat(64), HASH, CONTRACT, key, WALLET,
        usd(amount));

    jdbc.update(
        """
            INSERT INTO core_banking_settlement_notice (
                deposit_id,
                mint_outbox_id,
                transaction_hash,
                chain_id,
                contract_address,
                deposit_key,
                recipient,
                amount_units,
                idempotency_key
            )
            VALUES (?, ?, ?, 1337, ?, ?, ?, ?, ?)
            """, depositId, outboxId, "0x" + "c".repeat(64), CONTRACT, key, WALLET,
        usd(amount), "wusd-mint:" + depositId);
  }

  private void burn(long tokens, String status, boolean createObligation) {

    String id = UUID.randomUUID().toString();

    String burnId = WusdAbi.depositKey("burn-" + id);

    String reference = WusdAbi.depositKey(
        "reference-" + id);

    String tx = WusdAbi.depositKey("tx-" + id);

    Long authId = null;

    if (createObligation) {

      authId = jdbc.queryForObject(
          """
              INSERT INTO redemption_authorization (
                  chain_id,
                  contract_address,
                  payout_reference,
                  wallet_address,
                  amount_units,
                  bank_destination_token
              )
              VALUES (1337, ?, ?, ?, ?, ?)
              RETURNING id
              """, Long.class, CONTRACT, reference, WALLET, usd(tokens),
          "BANK-DEST-" + id);
    }

    Long eventId = jdbc.queryForObject(
        """
            INSERT INTO burn_event_inbox (
                chain_id,
                contract_address,
                block_number,
                block_hash,
                transaction_hash,
                log_index,
                burn_id,
                wallet_address,
                payout_reference,
                amount_units,
                status
            )
            VALUES (
                1337, ?, 100, ?, ?, 1,
                ?, ?, ?, ?, ?
            )
            RETURNING id
            """, Long.class, CONTRACT, HASH, tx, burnId, WALLET, reference,
        usd(tokens), createObligation ? "ELIGIBLE" : "QUARANTINED");

    if (createObligation) {

      jdbc.update(
          """
              INSERT INTO fiat_payout_obligation (
                  burn_event_id,
                  authorization_id,
                  payout_id,
                  bank_destination_token,
                  amount_units,
                  status,
                  bank_receipt_id
              )
              VALUES (?, ?, ?, ?, ?, ?, ?)
              """, eventId, authId, "PAYOUT-" + id, "BANK-DEST-" + id, usd(tokens),
          status, "ACKED".equals(status) ? "BANK-RECEIPT-" + id : null);
    }
  }

  @Test
  void readsMatchingLedgerAmounts() {

    checkpoint();
    verifiedMint("DEP-1001", 1001L, 1000);

    burn(100, "ACKED", true);
    burn(100, "READY", true);
    burn(50, null, false);

    DbSnapshot result = snapshots.read(SCOPE);

    assertEquals(usd(1000), result.verifiedMintUnits());

    assertEquals(usd(250), result.indexedBurnUnits());

    assertEquals(usd(100), result.acknowledgedPayoutUnits());

    assertEquals(usd(100), result.outstandingPayoutUnits());

    assertEquals(usd(50), result.quarantinedBurnUnits());

    assertEquals(0, result.missingBankingNotices());
    assertEquals(0, result.burnEventsWithoutObligations());
  }

  @Test
  void persistsReportAndFindings() {

    checkpoint();

    DbSnapshot db = snapshots.read(SCOPE);

    ChainSnapshot chain = new ChainSnapshot(100L, HASH, BigInteger.ZERO);

    Report report = evaluator.evaluate(SCOPE, db, chain);

    long runId = reports.save(report);

    assertTrue(runId > 0);

    String status = jdbc.queryForObject(
        """
            SELECT status
            FROM reconciliation_run
            WHERE id = ?
            """, String.class, runId);

    assertEquals("WARNING", status);

    Long findings = jdbc.queryForObject(
        """
            SELECT COUNT(*)
            FROM reconciliation_finding
            WHERE run_id = ?
            """, Long.class, runId);

    assertTrue(findings > 0);
  }

  @Test
  void missingMintVerificationIsVisible() {

    checkpoint();

    jdbc.update(
        """
            INSERT INTO mint_intent (
                outbox_id,
                deposit_id,
                chain_id,
                contract_address,
                deposit_key,
                recipient,
                amount_units
            )
            VALUES (9999, ?, 1337, ?, ?, ?, ?)
            """, "DEP-UNVERIFIED", CONTRACT,
        WusdAbi.depositKey("DEP-UNVERIFIED"), WALLET,
        usd(50));

    DbSnapshot result = snapshots.read(SCOPE);

    assertEquals(1L, result.unverifiedMintIntents());

    assertEquals(BigInteger.ZERO, result.verifiedMintUnits());
  }
}
