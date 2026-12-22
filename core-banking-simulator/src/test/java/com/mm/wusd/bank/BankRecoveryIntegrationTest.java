package com.mm.wusd.bank;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

import com.mm.wusd.bank.BankModel.DepositRequest;
import com.mm.wusd.bank.BankModel.PayoutAuthorizationRequest;
import com.mm.wusd.bank.BankModel.PayoutRequest;

@Testcontainers
@SpringBootTest(properties = { "bank.outbox.enabled=false" })
class BankRecoveryIntegrationTest {

  private static final long CHAIN_ID = 1337L;
  private static final String CONTRACT = "0x2222222222222222222222222222222222222222";
  private static final String WALLET = "0x1111111111111111111111111111111111111111";
  private static final String BURN_ID = "0x" + "33".repeat(32);
  private static final String REFERENCE = "0x" + "44".repeat(32);

  @Container
  static final GenericContainer<?> SOURCE = postgres("bank");

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", () -> jdbcUrl(SOURCE, "bank"));
    registry.add("spring.datasource.username", () -> "bank");
    registry.add("spring.datasource.password", () -> "test-password");

    registry.add("bank.deployment.chain-id", () -> CHAIN_ID);
    registry.add("bank.deployment.contract-address", () -> CONTRACT);

    registry.add("bank.security.audit-token", () -> "test-audit-token-01234567890123456789");
    registry.add("bank.security.operation-token", () -> "test-operation-token-01234567890123456789");
  }

  @Autowired
  BankLedgerService ledger;

  @TempDir
  Path temporaryDirectory;

  @Test
  void restoredBankReturnsOriginalDepositAndPayoutReceiptsWithoutDuplicateFinancialPosting() throws Exception {

    DepositRequest deposit = new DepositRequest("DEP-BANK-DR-001", "USER-DR", WALLET, new BigDecimal("250.50"), "USD");

    var originalDeposit = ledger.deposit(deposit);

    BigInteger payoutAmount = new BigInteger("100000000");

    ledger.authorizePayout(new PayoutAuthorizationRequest(BURN_ID, REFERENCE, WALLET, payoutAmount));

    String payoutId = "wusd-burn:" + CHAIN_ID + ":" + CONTRACT + ":" + BURN_ID;

    PayoutRequest payout = new PayoutRequest(BURN_ID, REFERENCE, WALLET, payoutAmount);

    var originalPayout = ledger.payout(payoutId, payoutId, payout);

    assertEquals("SETTLED", originalPayout.status());

    var dump = SOURCE.execInContainer("pg_dump", "-U", "bank", "-d", "bank", "-Fc", "-f", "/tmp/bank.dump");

    assertEquals(0, dump.getExitCode(), "Bank database dump failed");

    Path archive = temporaryDirectory.resolve("bank.dump");

    SOURCE.copyFileFromContainer("/tmp/bank.dump", archive.toString());

    try (GenericContainer<?> target = postgres("bank_restored")) {

      target.start();

      target.copyFileToContainer(MountableFile.forHostPath(archive.toString()), "/tmp/bank.dump");

      var restore = target.execInContainer("pg_restore", "--exit-on-error", "--single-transaction", "--no-owner",
          "--no-privileges",
          "-U", "bank", "-d", "bank_restored", "/tmp/bank.dump");

      assertEquals(0, restore.getExitCode(), "Bank database restoration failed");

      var dataSource = new DriverManagerDataSource(jdbcUrl(target, "bank_restored"), "bank", "test-password");

      JdbcTemplate jdbc = new JdbcTemplate(dataSource);

      var transactionManager = new DataSourceTransactionManager(dataSource);

      var recoveredLedger = new BankLedgerService(jdbc, transactionManager, CHAIN_ID, CONTRACT);

      var recoveredDeposit = recoveredLedger.deposit(deposit);

      var recoveredPayout = recoveredLedger.payout(payoutId, payoutId, payout);

      assertEquals(originalDeposit.bankReceiptId(), recoveredDeposit.bankReceiptId());
      assertEquals(originalPayout.bankReceiptId(), recoveredPayout.bankReceiptId());
      assertEquals("SETTLED", recoveredPayout.status());

      assertEquals(2L, jdbc.queryForObject("SELECT count(*) FROM bank_ledger_entry", Long.class));
      assertEquals(2L, jdbc.queryForObject("SELECT count(*) FROM bank_journal", Long.class));

      assertEquals(1L, jdbc.queryForObject("""
          SELECT count(*) FROM bank_ledger_entry WHERE flow = 'MINT'
          """, Long.class));

      assertEquals(1L, jdbc.queryForObject("""
          SELECT count(*) FROM bank_ledger_entry WHERE flow = 'BURN'
          """, Long.class));

      assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM bank_deposit_outbox", Long.class));

      BigDecimal balance = jdbc.queryForObject("""
          SELECT amount_units FROM bank_backing_balance WHERE singleton_id = 1
          """, BigDecimal.class);

      assertNotNull(balance);
      assertEquals(new BigInteger("150500000"), balance.toBigIntegerExact());
    }
  }

  private static GenericContainer<?> postgres(String database) {

    return new GenericContainer<>("postgres:17-alpine")
        .withEnv("POSTGRES_DB", database)
        .withEnv("POSTGRES_USER", "bank")
        .withEnv("POSTGRES_PASSWORD", "test-password")
        .withExposedPorts(5432)
        .waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*\\s", 2));
  }

  private static String jdbcUrl(GenericContainer<?> container, String database) {

    return "jdbc:postgresql://" + container.getHost() + ":" + container.getMappedPort(5432) + "/" + database;
  }
}
