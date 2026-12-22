package com.mm.wusd.bank;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@ActiveProfiles("security")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "spring.flyway.enabled=true",
    "bank.outbox.enabled=false",
    "management.server.port=0"
})
class BankSecurityIntegrationTest {

  private static final String AUDIT = "a".repeat(64);
  private static final String OPERATION = "b".repeat(64);
  private static final String PREVIOUS_OPERATION = "c".repeat(64);
  private static final String DEPOSIT = "d".repeat(64);
  private static final String AUTHORIZER = "e".repeat(64);
  private static final String METRICS = "f".repeat(64);

  private static final String WALLET = "0x" + "1".repeat(40);
  private static final String CONTRACT = "0x" + "2".repeat(40);
  private static final String BURN = "0x" + "3".repeat(64);
  private static final String REFERENCE = "0x" + "4".repeat(64);

  @Container
  static final GenericContainer<?> POSTGRES = new GenericContainer<>("postgres:17-alpine")
      .withEnv("POSTGRES_DB", "bank")
      .withEnv("POSTGRES_USER", "bank")
      .withEnv("POSTGRES_PASSWORD", "test-password")
      .withExposedPorts(5432)
      .waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*\\s", 2));

  @DynamicPropertySource
  static void configure(DynamicPropertyRegistry registry) {

    registry.add("spring.datasource.url",
        () -> "jdbc:postgresql://" + POSTGRES.getHost() + ":" + POSTGRES.getMappedPort(5432) + "/bank");

    registry.add("spring.datasource.username", () -> "bank");
    registry.add("spring.datasource.password", () -> "test-password");

    registry.add("bank.security.audit-token", () -> AUDIT);
    registry.add("bank.security.operation-token", () -> OPERATION);
    registry.add("bank.security.previous-operation-token", () -> PREVIOUS_OPERATION);
    registry.add("bank.security.deposit-token", () -> DEPOSIT);
    registry.add("bank.security.payout-authorization-token", () -> AUTHORIZER);

    registry.add("wusd.security.metrics-token", () -> METRICS);
    registry.add("bank.deployment.chain-id", () -> 1337);
    registry.add("bank.deployment.contract-address", () -> CONTRACT);
  }

  @LocalServerPort
  int port;

  @LocalManagementPort
  int managementPort;

  @Autowired
  JdbcTemplate jdbc;

  private final HttpClient http = HttpClient.newBuilder()
      .connectTimeout(Duration.ofSeconds(2))
      .build();

  @Test
  void separatesBankPermissionsAndPreservesPayoutIdentityDuringRotation() throws Exception {

    String deposit = """
        {
          "depositId":"SEC-DEPOSIT-1",
          "userId":"SEC-USER-1",
          "walletAddress":"%s",
          "amount":10.00,
          "currency":"USD"
        }
        """.formatted(WALLET);

    assertEquals(401, send(port, "POST", "/api/v1/fiat-deposits", "invalid", deposit, null).statusCode());

    assertEquals(403, send(port, "POST", "/api/v1/fiat-deposits", OPERATION, deposit, null).statusCode());
    assertEquals(403, send(port, "POST", "/api/v1/fiat-deposits", AUDIT, deposit, null).statusCode());

    assertEquals(200, send(port, "POST", "/api/v1/fiat-deposits", DEPOSIT, deposit, null).statusCode());
    assertEquals(200, send(port, "POST", "/api/v1/fiat-deposits", DEPOSIT, deposit, null).statusCode());

    assertEquals(1L, jdbc.queryForObject(
        "SELECT count(*) FROM bank_ledger_entry WHERE operation_id = 'deposit:SEC-DEPOSIT-1'", Long.class));

    String payout = """
        {
          "burnId":"%s",
          "payoutReference":"%s",
          "wallet":"%s",
          "amountUnits":1000000
        }
        """.formatted(BURN, REFERENCE, WALLET);

    assertEquals(403, send(port, "POST", "/api/v1/payout-authorizations", OPERATION, payout, null).statusCode());
    assertEquals(204, send(port, "POST", "/api/v1/payout-authorizations", AUTHORIZER, payout, null).statusCode());

    String payoutId = "wusd-burn:1337:" + CONTRACT + ":" + BURN;
    String endpoint = "/api/v1/fiat-payouts/" + payoutId;

    assertEquals(403, send(port, "PUT", endpoint, AUDIT, payout, payoutId).statusCode());

    var first = send(port, "PUT", endpoint, PREVIOUS_OPERATION, payout, payoutId);
    var recovered = send(port, "PUT", endpoint, OPERATION, payout, payoutId);

    assertEquals(200, first.statusCode());
    assertEquals(200, recovered.statusCode());
    assertEquals(first.body(), recovered.body());

    assertEquals(1L, jdbc.queryForObject(
        "SELECT count(*) FROM bank_ledger_entry WHERE operation_id = ?", Long.class, "payout:" + payoutId));
  }

  @Test
  void protectsSeparateManagementServer() throws Exception {

    assertNotEquals(port, managementPort);

    assertEquals(403, send(port, "GET", "/actuator/prometheus", METRICS, null, null).statusCode());

    assertEquals(200, send(managementPort, "GET", "/actuator/health", null, null, null).statusCode());
    assertEquals(401, send(managementPort, "GET", "/actuator/prometheus", null, null, null).statusCode());
    assertEquals(401, send(managementPort, "GET", "/actuator/prometheus", OPERATION, null, null).statusCode());
    assertEquals(200, send(managementPort, "GET", "/actuator/prometheus", METRICS, null, null).statusCode());

    assertEquals(403, send(managementPort, "GET", "/actuator/env", METRICS, null, null).statusCode());
  }

  private HttpResponse<String> send(int targetPort, String method, String path, String token, String body, String key)
      throws Exception {

    var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + targetPort + path))
        .timeout(Duration.ofSeconds(10));

    if (token != null) {
      request.header("Authorization", "Bearer " + token);
    }

    if (key != null) {
      request.header("Idempotency-Key", key);
    }

    if (body != null) {
      request.header("Content-Type", "application/json");
      request.method(method, HttpRequest.BodyPublishers.ofString(body));
    } else {
      request.method(method, HttpRequest.BodyPublishers.noBody());
    }

    return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }
}
