package com.mm.wusd.bank;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "bank.outbox.enabled=false")
class BankMintNoticeIntegrationTest {

  private static final String TOKEN = "test-operation-token-01234567890123456789";
  private static final String WALLET = "0x" + "1".repeat(40);
  private static final String CONTRACT = "0x" + "2".repeat(40);

  @Container
  static final GenericContainer<?> POSTGRES = new GenericContainer<>("postgres:17-alpine")
      .withEnv("POSTGRES_DB", "bank")
      .withEnv("POSTGRES_USER", "bank")
      .withEnv("POSTGRES_PASSWORD", "test-password")
      .withExposedPorts(5432)
      .waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*\\s", 2));

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url",
        () -> "jdbc:postgresql://" + POSTGRES.getHost() + ":" + POSTGRES.getMappedPort(5432) + "/bank");
    registry.add("spring.datasource.username", () -> "bank");
    registry.add("spring.datasource.password", () -> "test-password");
    registry.add("bank.security.operation-token", () -> TOKEN);
    registry.add("bank.deployment.chain-id", () -> 1337L);
    registry.add("bank.deployment.contract-address", () -> CONTRACT);
  }

  @Autowired
  private BankLedgerService ledger;

  @Autowired
  private JdbcTemplate jdbc;

  @LocalServerPort
  private int port;

  @Test
  void concurrentAcknowledgmentsDoNotCreateFinancialPostings() throws Exception {
    String id = "NOTICE-" + UUID.randomUUID();

    ledger.deposit(new BankModel.DepositRequest(id, "USER-1", WALLET, new BigDecimal("250.50"), "USD"));

    var notice = new BankMintNoticeController.Notice(id, 1337, "0x" + "a".repeat(64), CONTRACT,
        BankEventKeys.depositKey(id), WALLET, BigInteger.valueOf(250_500_000));

    RestClient http = RestClient.builder().baseUrl("http://localhost:" + port).build();

    try (var executor = Executors.newFixedThreadPool(2)) {
      var first = executor.submit(() -> acknowledge(http, id, notice));
      var second = executor.submit(() -> acknowledge(http, id, notice));

      first.get(20, TimeUnit.SECONDS);
      second.get(20, TimeUnit.SECONDS);
    }

    assertEquals(1L, count("SELECT count(*) FROM bank_mint_settlement_notice WHERE deposit_id = ?", id));
    assertEquals(1L, count("SELECT count(*) FROM bank_ledger_entry WHERE operation_id = ?", "deposit:" + id));

    assertEquals(1L, count("""
        SELECT count(*)
        FROM bank_journal j
        JOIN bank_ledger_entry l ON l.ledger_entry_id = j.ledger_entry_id
        WHERE l.operation_id = ?
        """, "deposit:" + id));

    var conflicting = new BankMintNoticeController.Notice(id, 1337, "0x" + "b".repeat(64), CONTRACT,
        BankEventKeys.depositKey(id), WALLET, BigInteger.valueOf(250_500_000));

    var exception = assertThrows(RestClientResponseException.class, () -> acknowledge(http, id, conflicting));

    assertEquals(409, exception.getStatusCode().value());
  }

  private void acknowledge(RestClient http, String id, BankMintNoticeController.Notice notice) {
    http.put().uri("/api/v1/mint-settlements/{id}", id)
        .header("Authorization", "Bearer " + TOKEN)
        .header("Idempotency-Key", "wusd-mint:" + id)
        .body(notice)
        .retrieve()
        .toBodilessEntity();
  }

  private long count(String sql, String value) {
    return jdbc.queryForObject(sql, Long.class, value);
  }
}
