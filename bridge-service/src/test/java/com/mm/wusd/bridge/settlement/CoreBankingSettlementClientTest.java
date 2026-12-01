
package com.mm.wusd.bridge.settlement;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CoreBankingSettlementClientTest {

  private HttpServer server;

  @AfterEach
  void stop() {
    if (server != null) {
      server.stop(0);
    }
  }

  @Test
  void retryAfterLostResponseDoesNotCreateSecondSettlement()
    throws Exception {

    Map<String, String> accepted =
      new ConcurrentHashMap<>();

    AtomicInteger requests = new AtomicInteger();

    server = HttpServer.create(
      new InetSocketAddress("127.0.0.1", 0),
      0
    );

    server.createContext(
      "/api/v1/mint-settlements/",
      exchange -> {

        String key = exchange.getRequestHeaders()
                             .getFirst("Idempotency-Key");

        String body = new String(
          exchange.getRequestBody().readAllBytes(),
          StandardCharsets.UTF_8
        );

        String previous =
          accepted.putIfAbsent(key, body);

        int status;

        if (previous != null
            && !previous.equals(body)) {
          status = 409;

        } else if (requests.incrementAndGet() == 1) {
          // Model: Core Banking accepted the
          // settlement but acknowledgment failed.
          status = 503;

        } else {
          // Same key, same payload: no new
          // financial settlement is created.
          status = 200;
        }

        exchange.sendResponseHeaders(status, -1);
        exchange.close();
      }
    );

    server.start();

    String baseUrl =
      "http://127.0.0.1:"
      + server.getAddress().getPort();

    CoreBankingSettlementClient client =
      new CoreBankingSettlementClient(
        JsonMapper.builder().build(),
        baseUrl
      );

    SettlementNotice notice = new SettlementNotice(
      1L,
      "DEP-1001",
      "wusd-mint:DEP-1001",
      "0x" + "a".repeat(64),
      1337L,
      "0x2222222222222222222222222222222222222222",
      "0x" + "b".repeat(64),
      "0x1111111111111111111111111111111111111111",
      BigInteger.valueOf(250_500_000),
      "pod-A",
      1L
    );

    // First call: server processed the request,
    // but the client did not receive success.
    assertThrows(
      IllegalStateException.class,
      () -> client.acknowledge(notice)
    );

    // Second call: same key and payload.
    assertDoesNotThrow(
      () -> client.acknowledge(notice)
    );

    assertEquals(1, accepted.size());
    assertEquals(2, requests.get());

    assertTrue(
      accepted.containsKey(
        "wusd-mint:DEP-1001"
      )
    );
  }
}

