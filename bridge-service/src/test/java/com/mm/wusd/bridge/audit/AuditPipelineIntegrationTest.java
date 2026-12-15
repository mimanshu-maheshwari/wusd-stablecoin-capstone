package com.mm.wusd.bridge.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.sql.SQLException;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import com.mm.wusd.bridge.audit.AuditModel.BankEntry;
import com.mm.wusd.bridge.audit.AuditModel.BankSnapshot;
import com.mm.wusd.bridge.audit.AuditModel.ChainSnapshot;
import com.mm.wusd.bridge.audit.AuditModel.Finding;
import com.mm.wusd.bridge.audit.AuditModel.Flow;
import com.mm.wusd.bridge.audit.AuditModel.Report;
import com.mm.wusd.bridge.audit.AuditModel.State;

class AuditPipelineIntegrationTest {

  private static final long CHAIN_ID = 1337L;

  private static final String CONTRACT = "0x" + "a".repeat(40);

  private static final String ALICE = "0x" + "b".repeat(40);

  private static final Instant CUTOFF = Instant.parse("2026-12-15T00:00:00Z");

  private static final GenericContainer<?> POSTGRES = new GenericContainer<>(
      DockerImageName.parse("postgres:17-alpine"))
      .withEnv("POSTGRES_DB", "wusd")
      .withEnv("POSTGRES_USER", "wusd")
      .withEnv("POSTGRES_PASSWORD", "wusd")
      .withExposedPorts(5432);

  private static DataSource dataSource;
  private static JdbcTemplate jdbc;
  private static AuditStore store;

  @BeforeAll
  static void startDatabase() {

    POSTGRES.start();

    String url = "jdbc:postgresql://"
        + POSTGRES.getHost()
        + ":"
        + POSTGRES.getMappedPort(5432)
        + "/wusd";

    dataSource = new DriverManagerDataSource(
        url, "wusd", "wusd");

    // Verify the real migration chain V1 through V12.
    Flyway.configure()
        .dataSource(dataSource)
        .locations("classpath:db/migration")
        .load()
        .migrate();

    jdbc = new JdbcTemplate(dataSource);

    store = new AuditStore(
        jdbc,
        new DataSourceTransactionManager(
            dataSource));
  }

  @AfterAll
  static void stopDatabase() {
    POSTGRES.stop();
  }

  @BeforeEach
  void cleanAuditTables() {

    jdbc.execute(
        """
            TRUNCATE TABLE
                wusd_incident_history,
                wusd_remediation_command,
                wusd_remediation_decision,
                wusd_remediation_proposal,
                wusd_incident_evidence,
                wusd_incident,
                wusd_audit_case,
                wusd_audit_finding,
                wusd_audit_run
            """);
  }

  @Test
  void bankOutageIsPersistedAsBlockedNotPassed() {

    CoreBankingLedgerEvidence brokenBank = cutoff -> {
      throw new IllegalStateException(
          "Injected bank network outage");
    };

    AuditJob job = job(
        brokenBank,
        cutoff -> emptyChain());

    Report report = job.runAt(CUTOFF);

    assertEquals(State.BLOCKED, report.state());

    assertEquals(
        1,
        count("""
            SELECT count(*)
            FROM wusd_audit_run
            WHERE state = 'BLOCKED'
            """));

    assertEquals(
        1,
        count("""
            SELECT count(*)
            FROM wusd_audit_case
            WHERE code = 'BANK_SOURCE_UNAVAILABLE'
              AND status = 'OPEN'
            """));
  }

  @Test
  void staleBankSnapshotProducesBlockedRun() {

    CoreBankingLedgerEvidence staleBank = cutoff -> new BankSnapshot(
        "STALE",
        cutoff.minusSeconds(600),
        List.of());

    Report report = job(
        staleBank,
        cutoff -> emptyChain()).runAt(CUTOFF);

    assertEquals(State.BLOCKED, report.state());

    assertEquals(
        1,
        count("""
            SELECT count(*)
            FROM wusd_audit_case
            WHERE code = 'EVIDENCE_INCOMPLETE'
            """));
  }

  @Test
  void besuOutageIsPersistedAsBlocked() {

    CanonicalChainEvidence brokenChain = cutoff -> {
      throw new IllegalStateException(
          "Injected Besu RPC failure");
    };

    Report report = job(
        cutoff -> emptyBank(),
        brokenChain).runAt(CUTOFF);

    assertEquals(State.BLOCKED, report.state());

    assertEquals(
        1,
        count("""
            SELECT count(*)
            FROM wusd_audit_case
            WHERE code = 'CHAIN_SOURCE_UNAVAILABLE'
            """));
  }

  @Test
  void threePodsCreateOnePersistentCase() throws Exception {

    CoreBankingLedgerEvidence bank = cutoff -> new BankSnapshot(
        "BANK-SNAPSHOT-3PODS",
        CUTOFF.plusSeconds(1),
        List.of(mintBacking(1)));

    CanonicalChainEvidence chain = cutoff -> emptyChain();

    AuditJob job = job(bank, chain);

    try (var executor = Executors.newFixedThreadPool(3)) {

      var results = IntStream.range(0, 3)
          .mapToObj(i -> executor.submit(
              () -> job.runAt(CUTOFF)))
          .toList();

      for (var future : results) {
        assertEquals(
            State.EXCEPTIONS,
            future.get(
                30,
                TimeUnit.SECONDS).state());
      }
    }

    assertEquals(
        3,
        count("""
            SELECT count(*)
            FROM wusd_audit_run
            WHERE state = 'EXCEPTIONS'
            """));

    // Three observations, but one logical case.
    assertEquals(
        1,
        count("""
            SELECT count(*)
            FROM wusd_audit_case
            WHERE code = 'BACKING_WITHOUT_MINT'
            """));

    Long seenCount = jdbc.queryForObject(
        """
            SELECT seen_count
            FROM wusd_audit_case
            WHERE code = 'BACKING_WITHOUT_MINT'
            """,
        Long.class);

    assertEquals(3L, seenCount);
  }

  @Test
  void auditDbWriteFailureRollsBackEntireRun() {

    // Fault injection entirely inside PostgreSQL.
    jdbc.execute("""
        CREATE OR REPLACE FUNCTION
            inject_audit_failure()
        RETURNS trigger
        LANGUAGE plpgsql
        AS $$
        BEGIN
            RAISE EXCEPTION
                'injected audit write failure';
        END;
        $$
        """);

    jdbc.execute("""
        CREATE TRIGGER fail_audit_finding
        BEFORE INSERT ON wusd_audit_finding
        FOR EACH ROW
        EXECUTE FUNCTION inject_audit_failure()
        """);

    try {
      Report report = new Report(
          UUID.randomUUID(),
          CUTOFF,
          CHAIN_ID,
          CONTRACT,
          "BANK-SNAPSHOT-FAILURE",
          200L,
          key(200),
          State.EXCEPTIONS,
          0,
          BigInteger.valueOf(100_000_000),
          BigInteger.ZERO,
          BigInteger.ZERO,
          BigInteger.ZERO,
          List.of(new Finding(
              "BACKING_WITHOUT_MINT",
              Flow.MINT,
              key(1),
              "Injected discrepancy")));

      DataAccessException exception = assertThrows(
          DataAccessException.class,
          () -> store.record(report));

      SQLException sqlException = assertInstanceOf(
          SQLException.class,
          exception.getMostSpecificCause());

      assertEquals(
          "P0001",
          sqlException.getSQLState());

      assertTrue(sqlException.getMessage().contains("injected audit write failure"));
      // The run insertion must roll back too.

      assertEquals(
          0,
          count("""
              SELECT count(*)
              FROM wusd_audit_run
              """));

      assertEquals(
          0,
          count("""
              SELECT count(*)
              FROM wusd_audit_case
              """));
    } finally {

      jdbc.execute("""
          DROP TRIGGER IF EXISTS
              fail_audit_finding
          ON wusd_audit_finding
          """);

      jdbc.execute("""
          DROP FUNCTION IF EXISTS
              inject_audit_failure()
          """);
    }
  }

  @Test
  void laterPassDoesNotEraseEarlierAuditCase() {

    AuditJob failing = job(
        cutoff -> {
          throw new IllegalStateException("Bank initially unavailable");
        },
        cutoff -> emptyChain());

    Report failedRun = failing.runAt(CUTOFF);

    assertEquals(State.BLOCKED, failedRun.state());

    // External evidence recovers on the next run.
    AuditJob recovered = job(
        cutoff -> emptyBank(),
        cutoff -> emptyChain());

    Report passedRun = recovered.runAt(CUTOFF);

    assertEquals(State.PASS, passedRun.state());

    // Earlier exceptions remain available for review.
    assertEquals(
        1,
        count("""
            SELECT count(*)
            FROM wusd_audit_case
            WHERE code = 'BANK_SOURCE_UNAVAILABLE'
              AND status = 'OPEN'
            """));

    assertEquals(
        2,
        count("""
            SELECT count(*)
            FROM wusd_audit_run
            """));
  }

  @Test
  void auditCutoffIsPersistedWithoutTimezoneShift() {

    AuditJob job = job(
        cutoff -> emptyBank(),
        cutoff -> emptyChain());

    Report report = job.runAt(CUTOFF);

    assertEquals(State.PASS, report.state());

    OffsetDateTime persistedCutoff = jdbc.queryForObject(
        """
            SELECT cutoff_at
            FROM wusd_audit_run
            WHERE run_id = ?
            """,
        (rs, rowNum) -> rs.getObject(
            "cutoff_at",
            OffsetDateTime.class),
        report.runId());

    assertNotNull(persistedCutoff);

    assertEquals(
        CUTOFF,
        persistedCutoff.toInstant());
  }

  private AuditJob job(
      CoreBankingLedgerEvidence bank,
      CanonicalChainEvidence chain) {

    return new AuditJob(
        bank,
        chain,
        new TransactionAuditor(),
        store,
        CHAIN_ID,
        CONTRACT,
        1800L,
        3600L);
  }

  private static BankSnapshot emptyBank() {

    return new BankSnapshot(
        "BANK-EMPTY-SNAPSHOT",
        CUTOFF.plusSeconds(1),
        List.of());
  }

  private static ChainSnapshot emptyChain() {

    return new ChainSnapshot(
        CHAIN_ID,
        CONTRACT,
        200L,
        key(200),
        CUTOFF.plusSeconds(1),
        List.of());
  }

  private static BankEntry mintBacking(int id) {

    return new BankEntry(
        "BANK-MINT-" + id,
        Flow.MINT,
        key(id),
        ALICE,
        null,
        BigInteger.valueOf(100_000_000L),
        "MINT_BACKING_CREDIT",
        "USD",
        CUTOFF.minusSeconds(7200));
  }

  private static String key(int id) {
    return "0x" + "%064x".formatted(id);
  }

  private static int count(String sql) {

    return jdbc.queryForObject(
        sql,
        Integer.class);
  }
}
