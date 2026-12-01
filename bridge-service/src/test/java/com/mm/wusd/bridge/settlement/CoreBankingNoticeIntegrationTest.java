package com.mm.wusd.bridge.settlement;

import com.mm.wusd.bridge.outbox.MintOutboxRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(
  properties = {
    "spring.kafka.listener.auto-startup=false",
    "spring.kafka.listener.ack-mode=manual_immediate",
    "spring.kafka.admin.auto-create=false",
    "wusd.outbox.worker.enabled=false",
    "wusd.core-banking.notifier.enabled=false"
  }
)
class CoreBankingNoticeIntegrationTest {

  static final PostgreSQLContainer POSTGRES =
    new PostgreSQLContainer("postgres:17")
      .withDatabaseName("wusd_notice_it")
      .withUsername("test")
      .withPassword("test");

  static {
    POSTGRES.start();
  }

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add(
      "spring.datasource.url",
      POSTGRES::getJdbcUrl
    );
    registry.add(
      "spring.datasource.username",
      POSTGRES::getUsername
    );
    registry.add(
      "spring.datasource.password",
      POSTGRES::getPassword
    );
  }

  @Autowired
  JdbcTemplate jdbc;

  @Autowired
  MintOutboxRepository outbox;

  @Autowired
  CoreBankingNoticeRepository notices;

  @BeforeEach
  void clean() {
    jdbc.update("DELETE FROM core_banking_settlement_notice");
    jdbc.update("DELETE FROM mint_verification");
    jdbc.update("DELETE FROM mint_outbox");
  }

  private void seedNotice() {
    String depositId = "DEP-" + UUID.randomUUID();

    assertTrue(outbox.enqueue(depositId));

    Long outboxId = jdbc.queryForObject(
      """
        SELECT id FROM mint_outbox
        WHERE deposit_id = ?
        """,
      Long.class,
      depositId
    );

    String txHash =
      "0x" + UUID.randomUUID().toString()
                 .replace("-", "")
      + UUID.randomUUID().toString()
            .replace("-", "");

    String blockHash = "0x" + "b".repeat(64);
    String depositKey =
      com.mm.wusd.bridge.besu.WusdAbi
        .depositKey(depositId)
        .toLowerCase(java.util.Locale.ROOT);
    String contract =
      "0x2222222222222222222222222222222222222222";
    String recipient =
      "0x1111111111111111111111111111111111111111";

    jdbc.update(
      """
        INSERT INTO mint_verification (
            outbox_id, transaction_hash,
            block_hash, block_number, log_index,
            chain_id, contract_address,
            deposit_key, recipient, amount_units
        )
        VALUES (?, ?, ?, 25, 1, 1337, ?, ?, ?, 1000000)
        """,
      outboxId,
      txHash,
      blockHash,
      contract,
      depositKey,
      recipient
    );

    jdbc.update(
      """
        INSERT INTO core_banking_settlement_notice (
            deposit_id, mint_outbox_id,
            transaction_hash, chain_id,
            contract_address, deposit_key,
            recipient, amount_units, idempotency_key
        )
        VALUES (?, ?, ?, 1337, ?, ?, ?, 1000000, ?)
        """,
      depositId,
      outboxId,
      txHash,
      contract,
      depositKey,
      recipient,
      "wusd-mint:" + depositId
    );
  }

  @Test
  void threePodsClaimDistinctNotices() throws Exception {

    for (int i = 0; i < 24; i++) {
      seedNotice();
    }

    CountDownLatch ready = new CountDownLatch(3);
    CountDownLatch start = new CountDownLatch(1);

    try (
      ExecutorService pool =
        Executors.newFixedThreadPool(3)
    ) {

      List<Future<List<SettlementNotice>>> futures =
        new ArrayList<>();

      for (int pod = 0; pod < 3; pod++) {
        final int index = pod;

        futures.add(pool.submit(() -> {
          ready.countDown();

          if (!start.await(
            10, TimeUnit.SECONDS)) {
            throw new IllegalStateException(
              "Start signal timed out"
            );
          }

          return notices.claim(
            "pod-" + index,
            8,
            Duration.ofSeconds(60)
          );
        }));
      }

      assertTrue(
        ready.await(10, TimeUnit.SECONDS)
      );

      start.countDown();

      Set<Long> unique = new HashSet<>();

      for (var future : futures) {
        for (var notice :
          future.get(15, TimeUnit.SECONDS)) {

          assertTrue(
            unique.add(notice.id()),
            "Duplicate notice claim"
          );
        }
      }

      assertEquals(24, unique.size());
    }
  }

  @Test
  void expiredWorkerCannotAcknowledge() {

    seedNotice();

    SettlementNotice first =
      notices.claim(
        "pod-A",
        1,
        Duration.ofSeconds(60)
      ).getFirst();

    jdbc.update(
      """
        UPDATE core_banking_settlement_notice
        SET lease_expires_at =
            now() - INTERVAL '1 second'
        WHERE id = ?
        """,
      first.id()
    );

    SettlementNotice second =
      notices.claim(
        "pod-B",
        1,
        Duration.ofSeconds(60)
      ).getFirst();

    assertEquals(first.id(), second.id());

    assertEquals(
      first.leaseToken() + 1,
      second.leaseToken()
    );

    assertFalse(
      notices.markAcknowledged(first)
    );

    assertTrue(
      notices.markAcknowledged(second)
    );
  }

  @Test
  void retryPreservesSameIdempotencyKey() {

    seedNotice();

    SettlementNotice first =
      notices.claim(
        "pod-A",
        1,
        Duration.ofSeconds(60)
      ).getFirst();

    assertTrue(
      notices.scheduleRetry(
        first,
        "Simulated timeout"
      )
    );

    // Advance the retry schedule in the database.
    jdbc.update(
      """
        UPDATE core_banking_settlement_notice
        SET next_attempt_at =
            now() - INTERVAL '1 second'
        WHERE id = ?
        """,
      first.id()
    );

    SettlementNotice second =
      notices.claim(
        "pod-B",
        1,
        Duration.ofSeconds(60)
      ).getFirst();

    assertEquals(
      first.idempotencyKey(),
      second.idempotencyKey()
    );

    assertEquals(
      first.depositId(),
      second.depositId()
    );

    assertEquals(
      first.transactionHash(),
      second.transactionHash()
    );
  }
}

