package com.mm.wusd.bridge.resilience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.Testcontainers;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import com.sun.net.httpserver.HttpServer;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;

class NetworkFaultIntegrationTest {

  private static HttpServer upstream;

  private static ExecutorService upstreamExecutor;

  private static GenericContainer<?> toxiproxy;

  private static String proxyApi;

  private static String upstreamThroughProxy;

  private static final AtomicInteger REQUESTS = new AtomicInteger();

  private static final HttpClient HTTP = HttpClient.newBuilder()

      .connectTimeout(
          Duration.ofSeconds(2))

      .build();

  @BeforeAll
  static void startInfrastructure()
      throws Exception {

    upstream = HttpServer.create(

        new InetSocketAddress(
            "0.0.0.0",
            0),

        0);

    upstreamExecutor = Executors.newFixedThreadPool(4);

    upstream.setExecutor(
        upstreamExecutor);

    upstream.createContext(
        "/probe",

        exchange -> {

          REQUESTS.incrementAndGet();

          byte[] body = "AVAILABLE".getBytes(
              StandardCharsets.UTF_8);

          try (exchange) {

            exchange.sendResponseHeaders(
                200,
                body.length);

            exchange.getResponseBody()
                .write(body);
          }
        });

    upstream.start();

    int upstreamPort = upstream.getAddress().getPort();

    Testcontainers.exposeHostPorts(
        upstreamPort);

    toxiproxy = new GenericContainer<>(

        "ghcr.io/shopify/toxiproxy:2.12.0"

    )

        .withAccessToHost(true)

        .withExposedPorts(
            8474,
            8666)

        .waitingFor(

            Wait.forHttp("/version")

                .forPort(8474)

                .forStatusCode(200));

    toxiproxy.start();

    proxyApi = "http://"
        + toxiproxy.getHost()
        + ":"
        + toxiproxy.getMappedPort(8474);

    upstreamThroughProxy = "http://"
        + toxiproxy.getHost()
        + ":"
        + toxiproxy.getMappedPort(8666)
        + "/probe";

    management(

        "POST",

        "/proxies",

        """
            {
              "name": "dependency",
              "listen": "0.0.0.0:8666",
              "upstream": "host.testcontainers.internal:%d",
              "enabled": true
            }
            """.formatted(upstreamPort));
  }

  @AfterAll
  static void stopInfrastructure() {

    if (toxiproxy != null) {

      toxiproxy.stop();
    }

    if (upstream != null) {

      upstream.stop(0);
    }

    if (upstreamExecutor != null) {

      upstreamExecutor.shutdownNow();
    }
  }

  @Test
  void networkProxyForwardsHttpRequests() {

    String result = request(
        Duration.ofSeconds(5));

    assertEquals(
        "AVAILABLE",
        result);
  }

  @Test
  void fiveSecondLatencyIsTolerated()
      throws Exception {

    addLatency(5000);

    try {

      long started = System.nanoTime();

      String result = request(
          Duration.ofSeconds(7));

      long elapsedMillis = (System.nanoTime() - started)
          / 1_000_000;

      assertEquals(
          "AVAILABLE",
          result);

      assertTrue(
          elapsedMillis >= 4500);

    } finally {

      removeLatency();
    }
  }

  @Test
  void responseTimeoutDoesNotProveRequestWasNotProcessed()
      throws Exception {

    int before = REQUESTS.get();

    addLatency(5000);

    try {

      assertThrows(

          DependencyFailure.class,

          () -> request(
              Duration.ofSeconds(1)));

      assertTrue(
          REQUESTS.get() > before,

          "Upstream must have received "
              + "the timed-out request");

    } finally {

      removeLatency();
    }
  }

  @Test
  void repeatedNetworkFailuresOpenCircuit()
      throws Exception {

    var policies = new DependencyPolicies(

        new ResilienceSettings(
            4,
            2,
            50,
            100,
            Duration.ofSeconds(30),
            Duration.ofSeconds(30),
            1,
            1,
            Duration.ofMillis(10),
            2,
            100));

    var executor = new DependencyExecutor(policies);

    setProxyEnabled(false);

    try {

      for (int i = 0; i < 2; i++) {

        assertThrows(

            RuntimeException.class,

            () -> executor.executeOnce(

                Dependency.BESU_READ,

                Duration.ofSeconds(3),

                deadline -> request(

                    deadline.limit(
                        Duration.ofSeconds(2)))));
      }

      assertEquals(

          CircuitBreaker.State.OPEN,

          policies.policy(
              Dependency.BESU_READ).breaker()
              .getState());

    } finally {

      setProxyEnabled(true);
    }
  }

  private static String request(
      Duration timeout) {

    try {

      HttpRequest request = HttpRequest.newBuilder(

          URI.create(
              upstreamThroughProxy))

          .timeout(timeout)

          .GET()

          .build();

      var response = HTTP.send(

          request,

          HttpResponse.BodyHandlers
              .ofString());

      if (response.statusCode() != 200) {

        throw new DependencyFailure(

            FailureClassifier.classifyStatus(
                response.statusCode()),

            "Unexpected HTTP response");
      }

      return response.body();

    } catch (IOException exception) {

      throw new DependencyFailure(

          FailureClassifier.classify(
              exception),

          "HTTP transport failure",

          exception);

    } catch (InterruptedException exception) {

      Thread.currentThread()
          .interrupt();

      throw new DependencyFailure(

          FailureKind.INTERRUPTED,

          "HTTP call interrupted",

          exception);
    }
  }

  private static void addLatency(
      long milliseconds) throws Exception {

    management(

        "POST",

        "/proxies/dependency/toxics",

        """
            {
              "name": "response-latency",
              "type": "latency",
              "stream": "downstream",
              "toxicity": 1.0,
              "attributes": {
                "latency": %d,
                "jitter": 0
              }
            }
            """.formatted(milliseconds));
  }

  private static void removeLatency()
      throws Exception {

    management(

        "DELETE",

        "/proxies/dependency/toxics/"
            + "response-latency",

        null);
  }

  private static void setProxyEnabled(
      boolean enabled) throws Exception {

    management(

        "POST",

        "/proxies/dependency",

        """
            {
              "enabled": %s
            }
            """.formatted(enabled));
  }

  private static void management(

      String method,

      String path,

      String body

  ) throws Exception {

    HttpRequest.BodyPublisher publisher =

        body == null

            ? HttpRequest.BodyPublishers
                .noBody()

            : HttpRequest.BodyPublishers
                .ofString(body);

    HttpRequest request = HttpRequest.newBuilder(

        URI.create(proxyApi + path))

        .timeout(
            Duration.ofSeconds(10))

        .header(
            "Content-Type",
            "application/json")

        .method(
            method,
            publisher)

        .build();

    var response = HTTP.send(

        request,

        HttpResponse.BodyHandlers
            .ofString());

    assertTrue(

        response.statusCode() >= 200

            && response.statusCode() < 300,

        response.body());
  }
}
