package com.mm.wusd.bridge.burn;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.math.BigInteger;
import java.time.Duration;
import java.util.List;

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
class BurnRepositoryIntegrationTest {

  static final PostgreSQLContainer POSTGRES =
    new PostgreSQLContainer("postgres:17").
      withDatabaseName("burn_test").
      withUsername("test").
      withPassword("test");

  static {
    POSTGRES.start();
  }

  private static final String CONTRACT =
    "0x2222222222222222222222222222222222222222";

  private static final String WALLET =
    "0x1111111111111111111111111111111111111111";

  private static final String BLOCK = "0x" + "a".repeat(64);
  private static final String PARENT = "0x" + "b".repeat(64);
  private static final String TX = "0x" + "c".repeat(64);
  private static final String BURN_ID = "0x" + "d".repeat(64);
  private static final String REF = "0x" + "e".repeat(64);

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
    registry.add("spring.datasource.username", POSTGRES::getUsername);
    registry.add("spring.datasource.password", POSTGRES::getPassword);
  }

  @Autowired
  JdbcTemplate jdbc;

  @Autowired
  BurnRepository repository;

  @BeforeEach
  void clean() {

    jdbc.update("DELETE FROM fiat_payout_obligation");
    jdbc.update("DELETE FROM burn_event_inbox");
    jdbc.update("DELETE FROM redemption_authorization");
    jdbc.update("DELETE FROM burn_indexed_block");
    jdbc.update("DELETE FROM burn_scan_cursor");
  }

  private BurnEvent burn() {
    return new BurnEvent(
      1337L, CONTRACT, 0L, BLOCK, TX, 0L, BURN_ID, WALLET,
      REF, BigInteger.valueOf(250_500_000)
    );
  }

  private BurnRepository.ScannedBlock block() {
    return new BurnRepository.ScannedBlock(0L, BLOCK, PARENT);
  }

  private void authorize() {

    jdbc.update(
      """
        INSERT INTO redemption_authorization (
            chain_id,
            contract_address,
            payout_reference,
            wallet_address,
            amount_units,
            bank_destination_token
        )
        VALUES (1337, ?, ?, ?, 250500000, ?)
        """, CONTRACT, REF, WALLET, "BANK-DEST-1001"
    );
  }

  @Test
  void authorizedBurnCreatesOnePayout() {

    repository.initialize(1337L, CONTRACT, 0L);

    authorize();

    var claim = repository.claim(
      1337L, CONTRACT, "pod-A",
      Duration.ofSeconds(60)
    );

    assertNotNull(claim);

    repository.commitBlock(claim, block(), List.of(burn()));

    Long events = jdbc.queryForObject(
      "SELECT COUNT(*) FROM burn_event_inbox",
      Long.class
    );

    Long payouts = jdbc.queryForObject(
      "SELECT COUNT(*) FROM fiat_payout_obligation", Long.class);

    assertEquals(1L, events);
    assertEquals(1L, payouts);

    Long nextBlock = jdbc.queryForObject(
      """
        SELECT next_block
        FROM burn_scan_cursor
        WHERE chain_id = 1337
          AND contract_address = ?
        """, Long.class, CONTRACT
    );

    assertEquals(1L, nextBlock);
  }

  @Test
  void unauthorizedBurnIsQuarantined() {

    repository.initialize(1337L, CONTRACT, 0L);

    var claim = repository.claim(
      1337L, CONTRACT, "pod-A",
      Duration.ofSeconds(60)
    );

    repository.commitBlock(claim, block(), List.of(burn()));

    String status = jdbc.queryForObject(
      """
        SELECT status
        FROM burn_event_inbox
        """, String.class
    );

    assertEquals("QUARANTINED", status);

    Long payouts = jdbc.queryForObject(
      "SELECT COUNT(*) FROM fiat_payout_obligation", Long.class);

    assertEquals(0L, payouts);
  }

  @Test
  void staleScannerCannotCommit() {

    repository.initialize(1337L, CONTRACT, 0L);

    var claim = repository.claim(
      1337L, CONTRACT, "pod-A",
      Duration.ofSeconds(60)
    );

    jdbc.update(
      """
        UPDATE burn_scan_cursor
        SET lease_expires_at =
            now() - INTERVAL '1 second'
        """);

    assertThrows(
      IllegalStateException.class,
      () -> repository.commitBlock(claim, block(), List.of(burn()))
    );

    Long blocks = jdbc.queryForObject(
      "SELECT COUNT(*) FROM burn_indexed_block",
      Long.class
    );

    assertEquals(0L, blocks);
  }

  @Test
  void duplicateEventCannotCreateSecondPayout() {

    repository.initialize(1337L, CONTRACT, 0L);
    authorize();

    var claim = repository.claim(
      1337L, CONTRACT, "pod-A",
      Duration.ofSeconds(60)
    );

    assertThrows(
      org.springframework.dao.DataIntegrityViolationException.class,
      () -> repository.commitBlock(claim, block(), List.of(burn(), burn()))
    );

    Long events = jdbc.queryForObject(
      "SELECT COUNT(*) FROM burn_event_inbox",
      Long.class
    );

    Long payouts = jdbc.queryForObject(
      "SELECT COUNT(*) FROM fiat_payout_obligation", Long.class);

    assertEquals(0L, events);
    assertEquals(0L, payouts);
  }
}
