package com.mm.wusd.bridge.recovery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.file.Path;
import java.time.Duration;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import org.web3j.crypto.Credentials;
import org.web3j.crypto.Keys;

import com.mm.wusd.bridge.api.DepositRequest;
import com.mm.wusd.bridge.application.DepositService;
import com.mm.wusd.bridge.besu.MintIntentRepository;
import com.mm.wusd.bridge.besu.WusdMintSigningService;
import com.mm.wusd.bridge.besu.nonce.AttemptStateRepository;
import com.mm.wusd.bridge.besu.nonce.DistributedNonceAllocator;
import com.mm.wusd.bridge.inbox.FiatDepositRecordProcessor;
import com.mm.wusd.bridge.inbox.KafkaInboxRepository;
import com.mm.wusd.bridge.outbox.MintOutboxRepository;
import com.mm.wusd.bridge.persistence.JdbcDepositRepository;

@SpringBootTest(properties = {
    "spring.kafka.listener.auto-startup=false",
    "spring.kafka.admin.auto-create=false",
    "wusd.outbox.worker.enabled=false",
    "wusd.audit.enabled=false",
    "wusd.cluster.workers.enabled=false"
})
class FinancialRecoveryIntegrationTest {

  private static final long CHAIN_ID = 1337L;
  private static final String CONTRACT = "0x2222222222222222222222222222222222222222";
  private static final String WALLET = "0x1111111111111111111111111111111111111111";

  static final PostgreSQLContainer SOURCE = new PostgreSQLContainer("postgres:17")
      .withDatabaseName("wusd_dr_source")
      .withUsername("test")
      .withPassword("test");

  static {
    SOURCE.start();
  }

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", SOURCE::getJdbcUrl);
    registry.add("spring.datasource.username", SOURCE::getUsername);
    registry.add("spring.datasource.password", SOURCE::getPassword);
  }

  @Autowired
  JdbcTemplate sourceJdbc;

  @Autowired
  FiatDepositRecordProcessor processor;

  @Autowired
  MintOutboxRepository outbox;

  @Autowired
  MintIntentRepository intents;

  @Autowired
  DistributedNonceAllocator allocator;

  @Autowired
  WusdMintSigningService signing;

  @Autowired
  AttemptStateRepository attemptStates;

  @TempDir
  Path temporaryDirectory;

  @Test
  void restoredDatabasePreservesKafkaIdentityNonceAndUncertainSignedTransaction() throws Exception {

    String privateKey = Keys.createEcKeyPair().getPrivateKey().toString(16);

    String signer = Credentials.create(privateKey).getAddress();

    String depositId = "DEP-DR-001";

    DepositRequest request = new DepositRequest(depositId, "USER-DR", WALLET, new BigDecimal("250.50"), "USD");

    ConsumerRecord<String, String> original = record(depositId, 100L);

    var accepted = processor.process(original, request);

    assertTrue(accepted.newInboxRecord());
    assertTrue(accepted.newDeposit());

    var firstClaim = outbox.claimBatch("source-pod", 1, Duration.ofSeconds(120)).getFirst();

    intents.prepare(firstClaim, CHAIN_ID, CONTRACT);

    sourceJdbc.update("""
        INSERT INTO signer_nonce_cursor(chain_id, signer_address, next_nonce)
        VALUES (?, ?, 100)
        """, CHAIN_ID, signer);

    var originalReservation = allocator.reserve(firstClaim, CHAIN_ID, signer);

    var originalAttempt = signing.signFirst(firstClaim, privateKey, BigInteger.valueOf(1_000_000_000L),
        BigInteger.valueOf(200_000));

    attemptStates.prepareBroadcast(firstClaim, originalAttempt.attemptId());

    assertEquals("BROADCAST_UNKNOWN", sourceJdbc.queryForObject("""
        SELECT status FROM signed_transaction_attempt WHERE id = ?
        """, String.class, originalAttempt.attemptId()));

    // Simulate the process dying after durable preparation but before
    // the system learns the outcome of the broadcast.
    // No actual blockchain transaction is broadcast by this test.

    var dump = SOURCE.execInContainer("pg_dump", "-U", "test", "-d", "wusd_dr_source", "-Fc", "-f", "/tmp/bridge.dump");

    assertEquals(0, dump.getExitCode(), "Source database dump failed");

    Path archive = temporaryDirectory.resolve("bridge.dump");

    SOURCE.copyFileFromContainer("/tmp/bridge.dump", archive.toString());

    try (PostgreSQLContainer target = new PostgreSQLContainer("postgres:17")
        .withDatabaseName("wusd_dr_target")
        .withUsername("test")
        .withPassword("test")) {

      target.start();

      target.copyFileToContainer(MountableFile.forHostPath(archive.toString()), "/tmp/bridge.dump");

      var restore = target.execInContainer("pg_restore", "--exit-on-error", "--single-transaction", "--no-owner",
          "--no-privileges",
          "-U", "test", "-d", "wusd_dr_target", "/tmp/bridge.dump");

      assertEquals(0, restore.getExitCode(), "Database restoration failed");

      var dataSource = new DriverManagerDataSource(target.getJdbcUrl(), target.getUsername(), target.getPassword());

      JdbcTemplate jdbc = new JdbcTemplate(dataSource);

      TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));

      var recoveredOutbox = new MintOutboxRepository(jdbc);
      var recoveredIntents = new MintIntentRepository(jdbc);
      var recoveredAllocator = new DistributedNonceAllocator(jdbc);
      var recoveredSigning = new WusdMintSigningService(jdbc, recoveredIntents);

      var recoveredProcessor = new FiatDepositRecordProcessor(
          new KafkaInboxRepository(jdbc), new DepositService(new JdbcDepositRepository(jdbc)), recoveredOutbox);

      assertEquals("BROADCAST_UNKNOWN", jdbc.queryForObject("""
          SELECT status FROM signed_transaction_attempt WHERE id = ?
          """, String.class, originalAttempt.attemptId()));

      assertTrue(originalAttempt.signedRawTx().equals(jdbc.queryForObject("""
          SELECT signed_raw_tx FROM signed_transaction_attempt WHERE id = ?
          """, String.class, originalAttempt.attemptId())), "Original signed bytes were not preserved");

      var replay = tx.execute(status -> recoveredProcessor.process(original, request));

      assertNotNull(replay);
      assertFalse(replay.newInboxRecord());
      assertFalse(replay.newDeposit());

      var duplicate = tx.execute(status -> recoveredProcessor.process(record(depositId, 101L), request));

      assertNotNull(duplicate);
      assertTrue(duplicate.newInboxRecord());
      assertFalse(duplicate.newDeposit());

      // Test-only simulation of the original process's lease expiring.
      jdbc.update("""
          UPDATE mint_outbox SET lease_expires_at = now() - interval '1 second'
          WHERE id = ?
          """, firstClaim.id());

      var recoveredClaim = recoveredOutbox.claimBatch("recovery-pod", 1, Duration.ofSeconds(120)).getFirst();

      assertEquals(firstClaim.id(), recoveredClaim.id());
      assertTrue(recoveredClaim.leaseToken() > firstClaim.leaseToken());

      assertThrows(IllegalStateException.class,
          () -> tx.execute(status -> recoveredAllocator.reserve(firstClaim, CHAIN_ID, signer)));

      var recoveredReservation = tx.execute(status -> recoveredAllocator.reserve(recoveredClaim, CHAIN_ID, signer));

      assertNotNull(recoveredReservation);
      assertEquals(originalReservation.id(), recoveredReservation.id());
      assertEquals(BigInteger.valueOf(100), recoveredReservation.nonce());

      var recoveredAttempt = tx.execute(status -> recoveredSigning.signFirst(
          recoveredClaim, privateKey, BigInteger.valueOf(2_000_000_000L), BigInteger.valueOf(300_000)));

      assertNotNull(recoveredAttempt);
      assertEquals(originalAttempt.attemptId(), recoveredAttempt.attemptId());
      assertEquals(originalAttempt.transactionHash(), recoveredAttempt.transactionHash());

      assertTrue(originalAttempt.signedRawTx().equals(recoveredAttempt.signedRawTx()),
          "Recovery generated different signed bytes");

      assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM mint_operations", Long.class));
      assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM mint_outbox", Long.class));
      assertEquals(2L, jdbc.queryForObject("SELECT count(*) FROM kafka_inbox", Long.class));
      assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM signer_nonce_reservation", Long.class));
      assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM signed_transaction_attempt", Long.class));

      assertEquals(101L, jdbc.queryForObject("""
          SELECT next_nonce FROM signer_nonce_cursor WHERE chain_id = ? AND signer_address = ?
          """, BigDecimal.class, CHAIN_ID, signer).longValueExact());
    }
  }

  private ConsumerRecord<String, String> record(String depositId, long offset) {

    String payload = """
        {
            "eventType": "FiatDeposited",
            "depositId": "%s",
            "userId": "USER-DR",
            "walletAddress": "%s",
            "amount": 250.50,
            "currency": "USD"
        }
        """.formatted(depositId, WALLET);

    return new ConsumerRecord<>("fiat.deposited.v1", 3, offset, depositId, payload);
  }
}
