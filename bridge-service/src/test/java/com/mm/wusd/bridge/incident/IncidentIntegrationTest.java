package com.mm.wusd.bridge.incident;

import static com.mm.wusd.bridge.incident.IncidentModel.*;
import static org.junit.jupiter.api.Assertions.*;

import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.annotation.PersistenceExceptionTranslationPostProcessor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.server.ResponseStatusException;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

class IncidentIntegrationTest {

  private static final Actor MAKER = new Actor(
      "maker-1",
      Role.MAKER);

  private static final Actor CHECKER = new Actor(
      "checker-1",
      Role.CHECKER);

  private static final Actor EXECUTOR = new Actor(
      "executor-1",
      Role.EXECUTOR);

  private static final Actor VERIFIER = new Actor(
      "verifier-1",
      Role.VERIFIER);

  private static final String CONTRACT = "0x" + "22".repeat(20);

  private static final GenericContainer<?> POSTGRES = new GenericContainer<>(
      "postgres:17-alpine")
      .withEnv(
          "POSTGRES_DB",
          "wusd")
      .withEnv(
          "POSTGRES_USER",
          "wusd")
      .withEnv(
          "POSTGRES_PASSWORD",
          "test-password")
      .withExposedPorts(5432)
      .waitingFor(
          Wait.forLogMessage(
              ".*database system is ready to accept connections.*\\s",
              2));

  private static AnnotationConfigApplicationContext context;

  private static JdbcTemplate jdbc;

  private static IncidentStore store;

  private static IncidentService service;

  private static PlatformTransactionManager manager;

  private UUID caseId;

  @BeforeAll
  static void setup() {

    POSTGRES.start();

    var datasource = new DriverManagerDataSource();

    datasource.setUrl(
        "jdbc:postgresql://"
            + POSTGRES.getHost()
            + ":"
            + POSTGRES.getMappedPort(5432)
            + "/wusd");

    datasource.setUsername("wusd");

    datasource.setPassword("test-password");

    Flyway.configure()
        .dataSource(datasource)
        .locations("classpath:db/migration")
        .load()
        .migrate();

    context = new AnnotationConfigApplicationContext();

    context.registerBean(
        PersistenceExceptionTranslationPostProcessor.class);

    context.registerBean(
        DataSource.class,
        () -> datasource);

    context.registerBean(
        JdbcTemplate.class,
        () -> new JdbcTemplate(datasource));

    context.registerBean(
        PlatformTransactionManager.class,
        () -> new DataSourceTransactionManager(
            datasource));

    context.register(
        IncidentStore.class,
        IncidentService.class);

    context.refresh();

    jdbc = context.getBean(
        JdbcTemplate.class);

    store = context.getBean(
        IncidentStore.class);

    service = context.getBean(
        IncidentService.class);

    manager = context.getBean(
        PlatformTransactionManager.class);
  }

  @AfterAll
  static void cleanup() {

    if (context != null) {

      context.close();
    }

    POSTGRES.stop();
  }

  @BeforeEach
  void reset() {

    // Disposable Testcontainers database only.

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

    UUID runId = UUID.randomUUID();

    caseId = UUID.randomUUID();

    jdbc.update(
        """
            INSERT INTO wusd_audit_run (
                run_id,
                cutoff_at,
                chain_id,
                contract_address,
                state,
                finding_count
            )
            VALUES (?, ?, 1337, ?, 'EXCEPTIONS', 1)
            """,
        runId,
        Instant.now()
            .minusSeconds(600)
            .atOffset(ZoneOffset.UTC),
        CONTRACT);

    jdbc.update(
        """
            INSERT INTO wusd_audit_case (
                case_id,
                chain_id,
                contract_address,
                flow,
                event_key,
                code,
                first_run,
                last_run,
                status
            )
            VALUES (
                ?, 1337, ?, 'MINT',
                ?, 'AMOUNT_MISMATCH',
                ?, ?, 'OPEN'
            )
            """,
        caseId,
        CONTRACT,
        "0x" + "11".repeat(32),
        runId,
        runId);
  }

  @Test
  void repeatedOpeningReturnsSameIncident() {

    Incident first = service.open(caseId, MAKER);

    Incident second = service.open(caseId, MAKER);

    assertEquals(
        first.incidentId(),
        second.incidentId());

    assertEquals(
        1L,
        count("wusd_incident"));
  }

  @Test
  void proposalRequiresInvestigationEvidence() {

    Incident incident = service.open(caseId, MAKER);

    service.investigate(
        incident.incidentId(),
        MAKER);

    assertThrows(
        ResponseStatusException.class,

        () -> service.propose(
            incident.incidentId(),
            request(),
            MAKER));
  }

  @Test
  void makerCannotApproveOwnProposal() {

    Proposal proposal = createProposal();

    ResponseStatusException exception = assertThrows(
        ResponseStatusException.class,

        () -> service.decide(
            proposal.incidentId(),
            approval(proposal),
            MAKER));

    assertEquals(
        403,
        exception.getStatusCode()
            .value());

    assertEquals(
        0L,
        count(
            "wusd_remediation_decision"));
  }

  @Test
  void sameActorCannotApproveEvenWithCheckerRole() {

    Proposal proposal = createProposal();

    Actor conflictingIdentity = new Actor(
        MAKER.id(),
        Role.CHECKER);

    ResponseStatusException exception = assertThrows(
        ResponseStatusException.class,

        () -> service.decide(
            proposal.incidentId(),
            approval(proposal),
            conflictingIdentity));

    assertEquals(
        403,
        exception.getStatusCode()
            .value());
  }

  @Test
  void wrongProposalHashIsRejected() {

    Proposal proposal = createProposal();

    DecisionRequest invalid = new DecisionRequest(
        proposal.proposalId(),
        "0".repeat(64),
        true,
        "Invalid hash");

    assertThrows(
        ResponseStatusException.class,

        () -> service.decide(
            proposal.incidentId(),
            invalid,
            CHECKER));

    assertEquals(
        0L,
        count(
            "wusd_remediation_command"));
  }

  @Test
  void concurrentApprovalsCreateOnlyOneCommand()
      throws Exception {

    Proposal proposal = createProposal();

    AtomicInteger successes = new AtomicInteger();

    AtomicInteger conflicts = new AtomicInteger();

    try (var executor = Executors.newFixedThreadPool(3)) {

      var tasks = new java.util.ArrayList<java.util.concurrent.Future<?>>();

      for (int i = 0; i < 3; i++) {

        tasks.add(
            executor.submit(() -> {

              try {

                service.decide(
                    proposal.incidentId(),
                    approval(proposal),
                    CHECKER);

                successes.incrementAndGet();

              } catch (ResponseStatusException ex) {

                assertEquals(
                    409,
                    ex.getStatusCode()
                        .value());

                conflicts.incrementAndGet();
              }
            }));
      }

      for (var task : tasks) {

        task.get(
            20,
            TimeUnit.SECONDS);
      }
    }

    assertEquals(1, successes.get());

    assertEquals(2, conflicts.get());

    assertEquals(
        1L,
        count(
            "wusd_remediation_decision"));

    assertEquals(
        1L,
        count(
            "wusd_remediation_command"));
  }

  @Test
  void rejectedProposalCreatesNoCommand() {

    Proposal proposal = createProposal();

    Incident rejected = service.decide(
        proposal.incidentId(),

        new DecisionRequest(
            proposal.proposalId(),
            proposal.proposalHash(),
            false,
            "Insufficient evidence"),

        CHECKER);

    assertEquals(
        State.INVESTIGATING,
        rejected.state());

    assertEquals(
        0L,
        count(
            "wusd_remediation_command"));
  }

  @Test
  void unapprovedCommandCannotExecute() {

    Proposal proposal = createProposal();

    AtomicInteger calls = new AtomicInteger();

    RemediationExecutor executor = executor(command -> {

      calls.incrementAndGet();

      return new ExecutionReceipt(
          "unexpected");
    });

    assertThrows(
        ResponseStatusException.class,

        () -> executor.execute(
            proposal.incidentId(),
            EXECUTOR));

    assertEquals(0, calls.get());
  }

  @Test
  void successfulExecutionRequiresVerification() {

    Proposal proposal = createApprovedProposal();

    RemediationExecutor executor = executor(command -> new ExecutionReceipt(
        "receipt-1"));

    Incident result = executor.execute(
        proposal.incidentId(),
        EXECUTOR);

    assertEquals(
        State.AWAITING_VERIFICATION,
        result.state());

    String auditCaseStatus = jdbc.queryForObject(
        """
            SELECT status
            FROM wusd_audit_case
            WHERE case_id = ?
            """,
        String.class,
        caseId);

    assertEquals(
        "OPEN",
        auditCaseStatus);
  }

  @Test
  void successfulCommandCannotExecuteTwice() {

    Proposal proposal = createApprovedProposal();

    AtomicInteger calls = new AtomicInteger();

    RemediationExecutor executor = executor(command -> {

      calls.incrementAndGet();

      return new ExecutionReceipt(
          "receipt-1");
    });

    executor.execute(
        proposal.incidentId(),
        EXECUTOR);

    assertThrows(
        ResponseStatusException.class,

        () -> executor.execute(
            proposal.incidentId(),
            EXECUTOR));

    assertEquals(1, calls.get());
  }

  @Test
  void lostResponseRetriesSameFinancialIdentity() {

    Proposal proposal = createApprovedProposal();

    var effects = new ConcurrentHashMap<String, String>();

    AtomicBoolean loseFirstResponse = new AtomicBoolean(true);

    RemediationGateway gateway = command -> {

      String receipt = effects.computeIfAbsent(
          command.idempotencyKey(),

          key -> UUID.randomUUID()
              .toString());

      if (loseFirstResponse.getAndSet(false)) {

        throw new IllegalStateException(
            "Injected lost response");
      }

      return new ExecutionReceipt(receipt);
    };

    RemediationExecutor executor = executor(gateway);

    Incident first = executor.execute(
        proposal.incidentId(),
        EXECUTOR);

    assertEquals(
        State.EXECUTION_UNCERTAIN,
        first.state());

    Incident retry = executor.execute(
        proposal.incidentId(),
        EXECUTOR);

    assertEquals(
        State.AWAITING_VERIFICATION,
        retry.state());

    assertEquals(
        1,
        effects.size());

    Integer attempts = jdbc.queryForObject(
        """
            SELECT attempt_count
            FROM wusd_remediation_command
            WHERE incident_id = ?
            """,
        Integer.class,
        proposal.incidentId());

    assertEquals(
        2,
        attempts);
  }

  @Test
  void historySurvivesDatabaseRoundTrip() {

    Proposal proposal = createApprovedProposal();

    var events = store.history(
        proposal.incidentId());

    assertTrue(
        IncidentHashing.verifyHistory(
            proposal.incidentId(),
            events));
  }

  @Test
  void historyCannotBeUpdated() {

    Incident incident = service.open(caseId, MAKER);

    DataAccessException exception = assertThrows(
        DataAccessException.class,

        () -> jdbc.update(
            """
                UPDATE wusd_incident_history
                SET event_type = 'MODIFIED'
                WHERE incident_id = ?
                """,
            incident.incidentId()));

    SQLException cause = assertInstanceOf(
        SQLException.class,
        exception.getMostSpecificCause());

    assertEquals(
        "P0001",
        cause.getSQLState());

    assertTrue(
        cause.getMessage().contains(
            "Incident evidence is immutable"));
  }

  @Test
  void nonexistentVerificationRunCannotResolve() {

    Proposal proposal = createApprovedProposal();

    RemediationExecutor executor = executor(command -> new ExecutionReceipt(
        "receipt-1"));

    executor.execute(
        proposal.incidentId(),
        EXECUTOR);

    assertThrows(
        ResponseStatusException.class,

        () -> service.resolve(
            proposal.incidentId(),

            new ResolutionRequest(
                UUID.randomUUID(),
                "Invalid verification"),

            VERIFIER));

    assertEquals(
        State.AWAITING_VERIFICATION,

        store.getIncident(
            proposal.incidentId()).state());
  }

  @Test
  void commandCreationFailureRollsBackApproval() {

    Proposal proposal = createProposal();

    jdbc.execute(
        """
            CREATE FUNCTION
                inject_remediation_failure()
            RETURNS TRIGGER
            LANGUAGE plpgsql
            AS $$
            BEGIN
                RAISE EXCEPTION
                    'injected remediation failure';
            END;
            $$
            """);

    jdbc.execute(
        """
            CREATE TRIGGER
                inject_remediation_failure_trigger
            BEFORE INSERT
            ON wusd_remediation_command
            FOR EACH ROW
            EXECUTE FUNCTION
                inject_remediation_failure()
            """);

    try {

      DataAccessException exception = assertThrows(
          DataAccessException.class,

          () -> service.decide(
              proposal.incidentId(),
              approval(proposal),
              CHECKER));

      SQLException cause = assertInstanceOf(
          SQLException.class,
          exception.getMostSpecificCause());

      assertEquals(
          "P0001",
          cause.getSQLState());

      assertTrue(
          cause.getMessage().contains(
              "injected remediation failure"));

      assertEquals(
          State.AWAITING_APPROVAL,

          store.getIncident(
              proposal.incidentId()).state());

      assertEquals(
          0L,
          count(
              "wusd_remediation_decision"));

      assertEquals(
          0L,
          count(
              "wusd_remediation_command"));

    } finally {

      jdbc.execute(
          """
              DROP TRIGGER
                  inject_remediation_failure_trigger
              ON wusd_remediation_command
              """);

      jdbc.execute(
          """
              DROP FUNCTION
                  inject_remediation_failure()
              """);
    }
  }

  private Proposal createProposal() {

    Incident incident = service.open(caseId, MAKER);

    service.investigate(
        incident.incidentId(),
        MAKER);

    service.addEvidence(
        incident.incidentId(),

        new EvidenceRequest(
            EvidenceType.INVESTIGATION_NOTE,
            "test-reference",
            "Test investigation evidence"),

        MAKER);

    return service.propose(
        incident.incidentId(),
        request(),
        MAKER);
  }

  private Proposal createApprovedProposal() {

    Proposal proposal = createProposal();

    service.decide(
        proposal.incidentId(),
        approval(proposal),
        CHECKER);

    return proposal;
  }

  private ProposalRequest request() {

    return new ProposalRequest(
        Action.NO_FINANCIAL_ACTION,
        "{}",
        "Verification-only test");
  }

  private DecisionRequest approval(
      Proposal proposal) {

    return new DecisionRequest(
        proposal.proposalId(),
        proposal.proposalHash(),
        true,
        "Approved after investigation");
  }

  private RemediationExecutor executor(
      RemediationGateway gateway) {

    return new RemediationExecutor(
        store,
        gateway,
        manager);
  }

  private long count(String table) {

    Long count = jdbc.queryForObject(
        "SELECT count(*) FROM " + table,
        Long.class);

    assertNotNull(count);

    return count;
  }
}
