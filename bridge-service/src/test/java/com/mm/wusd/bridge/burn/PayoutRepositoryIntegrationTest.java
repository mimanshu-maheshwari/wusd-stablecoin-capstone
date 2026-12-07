package com.mm.wusd.bridge.burn;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(
  properties = {
    "spring.kafka.listener.auto-startup=false",
    "spring.kafka.admin.auto-create=false",
    "wusd.outbox.worker.enabled=false",
    "wusd.core-banking.notifier.enabled=false",
    "wusd.burn.indexer.enabled=false",
    "wusd.burn.payout.enabled=false"
  }
)
class PayoutRepositoryIntegrationTest {

  static final PostgreSQLContainer POSTGRES =
    new PostgreSQLContainer("postgres:17")
      .withDatabaseName("payout_test")
      .withUsername("test")
      .withPassword("test");

  static {
    POSTGRES.start();
  }

  private static final String CONTRACT =
    "0x2222222222222222222222222222222222222222";

  private static final String WALLET =
    "0x1111111111111111111111111111111111111111";

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
    registry.add("spring.datasource.username", POSTGRES::getUsername);
    registry.add("spring.datasource.password", POSTGRES::getPassword);
  }

  @Autowired
  JdbcTemplate jdbc;

  @Autowired
  BurnRepository burns;

  @Autowired
  PayoutRepository payouts;

  @BeforeEach
  void clean() {
    jdbc.update("DELETE FROM fiat_payout_obligation");
    jdbc.update("DELETE FROM burn_event_inbox");
    jdbc.update("DELETE FROM redemption_authorization");
    jdbc.update("DELETE FROM burn_indexed_block");
    jdbc.update("DELETE FROM burn_scan_cursor");
  }

  private void seed(int count) {
    burns.initialize(1337L, CONTRACT, 0L);
    for (int i = 1; i <= count; i++) {

      String burnId = hex(i);
      String reference = hex(i + 1000);
      String tx = hex(i + 2000);

      Long authId = jdbc.queryForObject(
        """
          INSERT INTO redemption_authorization (
              chain_id,
              contract_address,
              payout_reference,
              wallet_address,
              amount_units,
              bank_destination_token
          )
          VALUES (1337, ?, ?, ?, 1000000, ?)
          RETURNING id
          """, Long.class, CONTRACT, reference, WALLET, "BANK-DEST-" + i
      );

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
              1337, ?, 0, ?, ?, 0,
              ?, ?, ?, 1000000, 'ELIGIBLE'
          )
          RETURNING id
          """, Long.class, CONTRACT, hex(9000), tx, burnId, WALLET, reference
      );

      jdbc.update(
        """
          INSERT INTO fiat_payout_obligation (
              burn_event_id,
              authorization_id,
              payout_id,
              bank_destination_token,
              amount_units
          )
          VALUES (?, ?, ?, ?, 1000000)
          """, eventId, authId, "PAYOUT-" + i, "BANK-DEST-" + i
      );
    }
  }

  private static String hex(int value) {
    return "0x" + java.math.BigInteger.valueOf(value).toString(
      16).formatted().transform(s -> "0".repeat(64 - s.length()) + s);
  }

  @Test
  void threePodsCannotClaimSamePayout() throws Exception {

    seed(24);

    CountDownLatch ready = new CountDownLatch(3);
    CountDownLatch start = new CountDownLatch(1);

    try (
      ExecutorService pool = Executors.newFixedThreadPool(3)
    ) {

      List<Future<List<PayoutRepository.PayoutClaim>>> results =
        new ArrayList<>();

      for (int i = 0; i < 3; i++) {
        final String worker = "pod-" + i;

        results.add(pool.submit(() -> {
          ready.countDown();

          if (!start.await(10, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Start timed out");
          }

          return payouts.claim(worker, 8, Duration.ofSeconds(60));
        }));
      }

      assertTrue(ready.await(10, TimeUnit.SECONDS));

      start.countDown();

      Set<Long> unique = new HashSet<>();

      for (var result : results) {
        for (var claim : result.get(15, TimeUnit.SECONDS)) {

          assertTrue(unique.add(claim.id()));
        }
      }

      assertEquals(24, unique.size());
    }
  }

  @Test
  void staleWorkerCannotAcknowledgePayout() {

    seed(1);

    var first = payouts.claim("pod-A", 1, Duration.ofSeconds(60)).getFirst();

    jdbc.update(
      """
        UPDATE fiat_payout_obligation
        SET lease_expires_at =
            now() - INTERVAL '1 second'
        WHERE id = ?
        """, first.id()
    );

    var second = payouts.claim("pod-B", 1, Duration.ofSeconds(60)).getFirst();

    assertEquals(first.id(), second.id());

    assertEquals(first.leaseToken() + 1, second.leaseToken());

    assertFalse(payouts.markAcknowledged(first, "BANK-RECEIPT-OLD"));

    assertTrue(payouts.markAcknowledged(second, "BANK-RECEIPT-NEW"));
  }

  @Test
  void retryKeepsOriginalPayoutIdentity() {

    seed(1);

    var first = payouts.claim("pod-A", 1, Duration.ofSeconds(60)).getFirst();

    assertTrue(payouts.retry(first, "Simulated HTTP timeout"));

    jdbc.update(
      """
        UPDATE fiat_payout_obligation
        SET next_attempt_at =
            now() - INTERVAL '1 second'
        WHERE id = ?
        """, first.id()
    );

    var second = payouts.claim("pod-B", 1, Duration.ofSeconds(60)).getFirst();

    assertEquals(first.payoutId(), second.payoutId());
    assertEquals(first.bankDestinationToken(), second.bankDestinationToken());
    assertEquals(first.burn().amountUnits(), second.burn().amountUnits());
  }
}
