package com.mm.wusd.e2e;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;

import java.net.ServerSocket;
import java.net.URI;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import java.nio.file.Path;

import java.sql.DriverManager;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Tag("full-system")
class BankSystemIntegrationTest {

  private static final String WALLET = "0x1111111111111111111111111111111111111111";

  private static final String TEST_CONTRACT = "0x2222222222222222222222222222222222222222";

  private static final String TOPIC = "fiat.deposited.v1";

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final HttpClient HTTP = HttpClient.newHttpClient();

  private static InfrastructureEnvironment environment;

  private static ApplicationProcess bank;

  private static String bankUrl;

  @BeforeAll
  static void start() throws Exception {

    environment = new InfrastructureEnvironment();

    environment.start();

    createKafkaTopic();

    int bankPort;

    try (ServerSocket socket = new ServerSocket(0)) {

      bankPort = socket.getLocalPort();
    }

    bankUrl = "http://localhost:" + bankPort;

    Map<String, String> variables = new HashMap<>();

    variables.put(
        "BANK_PORT",
        Integer.toString(bankPort));

    variables.put(
        "BANK_DB_URL",
        environment.bankJdbcUrl());

    variables.put(
        "BANK_DB_USER",
        environment.bankUsername());

    variables.put(
        "BANK_DB_PASSWORD",
        environment.bankPassword());

    variables.put(
        "BANK_KAFKA_BOOTSTRAP",
        environment.kafkaBootstrapServers());

    variables.put(
        "BANK_AUDIT_TOKEN",
        environment.bankAuditToken());

    variables.put(
        "BANK_OPERATION_TOKEN",
        environment.bankOperationToken());

    variables.put(
        "BANK_CHAIN_ID",
        "1337");

    variables.put(
        "BANK_CONTRACT_ADDRESS",
        TEST_CONTRACT);

    variables.put(
        "BANK_OUTBOX_ENABLED",
        "true");

    Path jar = Path.of(
        "../core-banking-simulator",
        "build",
        "libs",
        "core-banking-simulator-0.0.1-SNAPSHOT.jar");

    bank = ApplicationProcess.start(
        jar,
        variables,
        Path.of(
            "build/e2e-logs/bank.log"));

    bank.awaitHealthy(
        bankUrl,
        Duration.ofSeconds(120));
  }

  @AfterAll
  static void stop() {

    if (bank != null) {

      bank.close();
    }

    if (environment != null) {

      environment.close();
    }
  }

  @Test
  void duplicateDepositCreatesOneFinancialPosting() {

    String depositId = "E2E-" + UUID.randomUUID();

    JsonNode first = deposit(
        depositId,
        "250.50");

    JsonNode second = deposit(
        depositId,
        "250.50");

    assertEquals(
        first.get("bankReceiptId").asString(),
        second.get("bankReceiptId").asString());

    assertEquals(
        "250500000",
        first.get("amountUnits").asString());

    assertEquals(
        1L,
        ledgerCount(depositId));

    Eventually.await(
        "bank outbox publication",
        Duration.ofSeconds(60),
        () -> isPublished(depositId));
  }

  @Test
  void independentSnapshotContainsCommittedDeposit() {

    String depositId = "E2E-" + UUID.randomUUID();

    JsonNode posted = deposit(
        depositId,
        "125.25");

    String eventKey = posted.get("eventKey").asString();

    Instant cutoff = Instant.now()
        .truncatedTo(ChronoUnit.MICROS);

    JsonNode snapshot = audit(cutoff);

    boolean found = false;

    for (JsonNode entry : snapshot.get("entries")) {

      if (eventKey.equals(
          entry.get("eventKey").asString())) {

        assertEquals(
            "125250000",
            entry.get("amountUnits").asString());

        assertEquals(
            "MINT_BACKING_CREDIT",
            entry.get("postingKind").asString());

        found = true;
      }
    }

    assertTrue(
        found,
        "Independent bank evidence is missing");
  }

  @Test
  void kafkaOutageDoesNotRollBackBankLedger() {

    String depositId = "E2E-OUTAGE-" + UUID.randomUUID();

    environment.stopKafka();

    try {

      JsonNode response = deposit(
          depositId,
          "50.00");

      assertEquals(
          "POSTED",
          response.get("status").asString());

      assertEquals(
          1L,
          ledgerCount(depositId));

      assertFalse(
          isPublished(depositId));

    } finally {

      environment.resumeKafka();
    }

    Eventually.await(
        "bank outbox recovery",
        Duration.ofSeconds(100),
        () -> isPublished(depositId));

    assertEquals(
        1L,
        ledgerCount(depositId));
  }

  private static void createKafkaTopic()
      throws Exception {

    try (Admin admin = Admin.create(
        Map.of(
            AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG,
            environment.kafkaBootstrapServers()))) {

      admin.createTopics(
          List.of(
              new NewTopic(
                  TOPIC,
                  6,
                  (short) 1)))
          .all().get();
    }
  }

  private JsonNode deposit(
      String depositId,
      String amount) {

    var body = JSON.createObjectNode();

    body.put("depositId", depositId);

    body.put("userId", "USER-E2E");

    body.put("walletAddress", WALLET);

    body.put(
        "amount",
        new BigDecimal(amount));

    body.put("currency", "USD");

    HttpRequest request = HttpRequest.newBuilder(
        URI.create(
            bankUrl
                + "/api/v1/fiat-deposits"))
        .timeout(
            Duration.ofSeconds(10))
        .header(
            "Content-Type",
            "application/json")
        .header(
            "Authorization",
            "Bearer "
                + environment.bankOperationToken())
        .POST(
            HttpRequest.BodyPublishers
                .ofString(
                    body.toString()))
        .build();

    return send(request);
  }

  private JsonNode audit(Instant cutoff) {

    HttpRequest request = HttpRequest.newBuilder(
        URI.create(
            bankUrl
                + "/internal/v1/audit/ledger-snapshot"
                + "?asOf="
                + cutoff))
        .timeout(
            Duration.ofSeconds(10))
        .header(
            "Authorization",
            "Bearer "
                + environment.bankAuditToken())
        .GET()
        .build();

    return send(request);
  }

  private JsonNode send(
      HttpRequest request) {

    try {

      HttpResponse<String> response = HTTP.send(
          request,
          HttpResponse.BodyHandlers
              .ofString());

      assertEquals(
          200,
          response.statusCode(),
          response.body());

      return JSON.readTree(
          response.body());

    } catch (InterruptedException exception) {

      Thread.currentThread().interrupt();

      throw new IllegalStateException(
          exception);

    } catch (Exception exception) {

      throw new IllegalStateException(
          exception);
    }
  }

  private long ledgerCount(
      String depositId) {

    try (
        var connection = DriverManager.getConnection(
            environment.bankJdbcUrl(),
            environment.bankUsername(),
            environment.bankPassword());

        var statement = connection.prepareStatement(
            """
                SELECT count(*)
                FROM bank_ledger_entry
                WHERE operation_id = ?
                """)) {

      statement.setString(
          1,
          "deposit:" + depositId);

      try (var result = statement.executeQuery()) {

        result.next();

        return result.getLong(1);
      }

    } catch (Exception exception) {

      throw new IllegalStateException(
          exception);
    }
  }

  private boolean isPublished(
      String depositId) {

    try (
        var connection = DriverManager.getConnection(
            environment.bankJdbcUrl(),
            environment.bankUsername(),
            environment.bankPassword());

        var statement = connection.prepareStatement(
            """
                SELECT EXISTS (
                    SELECT 1
                    FROM bank_deposit_outbox
                    WHERE kafka_key = ?
                      AND published_at
                          IS NOT NULL
                )
                """)) {

      statement.setString(
          1,
          depositId);

      try (var result = statement.executeQuery()) {

        result.next();

        return result.getBoolean(1);
      }

    } catch (Exception exception) {

      throw new IllegalStateException(
          exception);
    }
  }
}
