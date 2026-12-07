package com.mm.wusd.bridge.burn;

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

class CoreBankingPayoutClientTest {

  private HttpServer server;

  @AfterEach
  void stopServer() {
    if (server != null) {
      server.stop(0);
    }
  }

  @Test
  void lostResponseDoesNotCreateSecondPayout() throws Exception {

    Map<String, String> bankLedger = new ConcurrentHashMap<>();

    AtomicInteger requests = new AtomicInteger();

    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

    server.createContext(
      "/api/v1/fiat-payouts/", exchange -> {

        String key = exchange.getRequestHeaders().getFirst("Idempotency-Key");

        String body = new String(
          exchange.getRequestBody().readAllBytes(),
          StandardCharsets.UTF_8
        );

        String original = bankLedger.putIfAbsent(key, body);

        int requestNumber = requests.incrementAndGet();

        int status;

        if (original != null && !original.equals(body)) {
          status = 409;
        } else if (requestNumber == 1) {
          // Bank has already recorded the payout,
          // but the client receives an error.
          status = 503;
        } else {
          status = 200;
        }

        String response = """
          {
            "payoutId": "%s",
            "status": "SETTLED",
            "amountUnits": "250500000",
            "bankReceiptId": "BANK-RECEIPT-1001"
          }
          """.formatted(key);

        byte[] bytes = response.getBytes(StandardCharsets.UTF_8);

        exchange.sendResponseHeaders(status, bytes.length);

        try (
          var output = exchange.getResponseBody()
        ) {
          output.write(bytes);
        }
      }
    );

    server.start();

    String url = "http://127.0.0.1:"
                 + server.getAddress().getPort() + "/api/v1/fiat-payouts/";

    CoreBankingPayoutClient client =
      new CoreBankingPayoutClient(JsonMapper.builder().build(), url);

    BurnEvent burn = new BurnEvent(
      1337L,
      "0x2222222222222222222222222222222222222222",
      100L,
      "0x" + "a".repeat(64),
      "0x" + "b".repeat(64),
      0L,
      "0x" + "c".repeat(64),
      "0x1111111111111111111111111111111111111111",
      "0x" + "d".repeat(64),
      BigInteger.valueOf(250_500_000)
    );

    var claim = new PayoutRepository.PayoutClaim(
      1L, "PAYOUT-1001", burn,
      "BANK-DEST-1001", "pod-A", 1L
    );

    assertThrows(IllegalStateException.class, () -> client.pay(claim));
    String receipt = client.pay(claim);

    assertEquals("BANK-RECEIPT-1001", receipt);
    assertEquals(2, requests.get());

    // Two HTTP requests, one bank ledger entry.
    assertEquals(1, bankLedger.size());
    assertTrue(bankLedger.containsKey("PAYOUT-1001"));
  }
}