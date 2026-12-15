package com.mm.wusd.e2e;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.DriverManager;
import java.time.Duration;
import java.util.Map;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class InfrastructureIntegrationTest {

  private static InfrastructureEnvironment environment;

  private static FaultProxy proxy;

  @BeforeAll
  static void startInfrastructure() {

    environment = new InfrastructureEnvironment();

    environment.start();

    proxy = new FaultProxy(
        environment.toxiproxyApiUrl());

    proxy.createBesuProxy();
  }

  @AfterAll
  static void stopInfrastructure() {

    if (environment != null) {

      environment.close();
    }
  }

  @Test
  void independentDatabasesAreReachable()
      throws Exception {

    assertNotEquals(
        environment.bridgeJdbcUrl(),
        environment.bankJdbcUrl());

    try (
        var bridgeConnection = DriverManager.getConnection(
            environment.bridgeJdbcUrl(),
            environment.bridgeUsername(),
            environment.bridgePassword());

        var bankConnection = DriverManager.getConnection(
            environment.bankJdbcUrl(),
            environment.bankUsername(),
            environment.bankPassword())) {

      assertTrue(
          bridgeConnection.isValid(5));

      assertTrue(
          bankConnection.isValid(5));
    }
  }

  @Test
  void kafkaTopicCanBeCreated()
      throws Exception {

    try (Admin admin = Admin.create(
        Map.of(
            AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG,
            environment.kafkaBootstrapServers()))) {

      NewTopic topic = new NewTopic(
          "e2e.infrastructure.probe",
          6,
          (short) 1);

      admin.createTopics(
          java.util.List.of(topic)).all().get();

      assertTrue(
          admin.listTopics()
              .names()
              .get()
              .contains(topic.name()));
    }
  }

  @Test
  void realBesuRpcResponds() {

    RpcClient rpc = new RpcClient(
        environment.besuRpcUrl());

    Eventually.await(
        "Besu JSON-RPC readiness",
        Duration.ofSeconds(30),
        () -> rpc.chainId() > 0);

    assertTrue(
        rpc.blockNumber() >= 0);

    System.out.println(
        "Actual Besu chain ID: "
            + rpc.chainId());
  }

  @Test
  void proxyForwardsActualBesuRequests() {

    RpcClient direct = new RpcClient(
        environment.besuRpcUrl());

    RpcClient proxied = new RpcClient(
        environment.proxiedBesuRpcUrl());

    assertEquals(
        direct.chainId(),
        proxied.chainId());
  }

  @Test
  void proxyCanInjectFiveSecondRpcLatency() {

    RpcClient rpc = new RpcClient(
        environment.proxiedBesuRpcUrl());

    proxy.addResponseLatency(5000);

    try {

      long start = System.nanoTime();

      long chainId = rpc.chainId();

      Duration elapsed = Duration.ofNanos(
          System.nanoTime() - start);

      assertTrue(chainId > 0);

      assertTrue(
          elapsed.toMillis() >= 4500,
          "Expected approximately five seconds");

    } finally {

      proxy.removeLatency();
    }
  }

  @Test
  void rpcConnectivityRecoversAfterProxyOutage() {

    RpcClient rpc = new RpcClient(
        environment.proxiedBesuRpcUrl());

    proxy.setEnabled(false);

    try {

      assertThrows(
          IllegalStateException.class,
          rpc::chainId);

    } finally {

      proxy.setEnabled(true);
    }

    Eventually.await(
        "RPC recovery",
        Duration.ofSeconds(30),
        () -> rpc.chainId() > 0);
  }
}
