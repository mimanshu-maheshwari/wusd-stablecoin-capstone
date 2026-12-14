package com.mm.wusd.bridge.audit;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;

import com.mm.wusd.bridge.audit.AuditModel.BankSnapshot;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class HttpCoreBankingLedgerEvidenceTest {

  private HttpServer server;

  private static final Instant CUTOFF = Instant.parse("2026-12-15T00:00:00Z");

  @BeforeEach
  void start() throws IOException {

    server = HttpServer.create(
        new InetSocketAddress("127.0.0.1", 0),
        0);

    server.start();
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  @Test
  void readsAllPagesFromSameSnapshot() {

    AtomicInteger requests = new AtomicInteger();

    server.createContext(
        "/internal/v1/audit/ledger-snapshot",
        exchange -> {

          requests.incrementAndGet();

          if (!"Bearer test-token".equals(
              exchange.getRequestHeaders()
                  .getFirst("Authorization"))) {

            exchange.sendResponseHeaders(401, -1);
            exchange.close();
            return;
          }

          String query = exchange.getRequestURI()
              .getRawQuery();

          boolean secondPage = query != null
              && query.contains("cursor=NEXT");

          String entry = secondPage
              ? entryJson(2)
              : entryJson(1);

          String response = """
              {
                "snapshotId": "BANK-SNAPSHOT-001",
                "closedThrough": "2026-12-15T00:00:01Z",
                "totalEntries": 2,
                "nextCursor": %s,
                "entries": [%s]
              }
              """.formatted(
              secondPage ? "null" : "\"NEXT\"",
              entry);

          respond(exchange, 200, response);
        });

    HttpCoreBankingLedgerEvidence source = new HttpCoreBankingLedgerEvidence(
        url(),
        "test-token");

    BankSnapshot snapshot = source.fetchSnapshot(CUTOFF);

    assertEquals(
        "BANK-SNAPSHOT-001",
        snapshot.snapshotId());

    assertEquals(2, snapshot.entries().size());
    assertEquals(2, requests.get());
  }

  @Test
  void inconsistentSnapshotAcrossPagesIsRejected() {

    server.createContext(
        "/internal/v1/audit/ledger-snapshot",
        exchange -> {

          String query = exchange.getRequestURI()
              .getRawQuery();

          boolean secondPage = query != null
              && query.contains("cursor=NEXT");

          String response = """
              {
                "snapshotId": "%s",
                "closedThrough": "2026-12-15T00:00:01Z",
                "totalEntries": 2,
                "nextCursor": %s,
                "entries": [%s]
              }
              """.formatted(
              secondPage ? "CHANGED" : "ORIGINAL",
              secondPage ? "null" : "\"NEXT\"",
              entryJson(secondPage ? 2 : 1));

          respond(exchange, 200, response);
        });

    HttpCoreBankingLedgerEvidence source = new HttpCoreBankingLedgerEvidence(
        url(),
        "test-token");

    assertThrows(
        IllegalStateException.class,
        () -> source.fetchSnapshot(CUTOFF));
  }

  @Test
  void bankHttpFailureIsNotAnEmptyLedger() {

    server.createContext(
        "/internal/v1/audit/ledger-snapshot",
        exchange -> respond(
            exchange,
            503,
            "{\"error\":\"unavailable\"}"));

    HttpCoreBankingLedgerEvidence source = new HttpCoreBankingLedgerEvidence(
        url(),
        "test-token");

    assertThrows(
        RuntimeException.class,
        () -> source.fetchSnapshot(CUTOFF));
  }

  private String url() {
    return "http://127.0.0.1:"
        + server.getAddress().getPort();
  }

  private static String entryJson(int id) {

    return """
        {
          "ledgerEntryId": "BANK-%d",
          "flow": "MINT",
          "eventKey": "0x%064x",
          "wallet": "0xaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
          "payoutReference": null,
          "amountUnits": "100000000",
          "postingKind": "MINT_BACKING_CREDIT",
          "currency": "USD",
          "postedAt": "2026-12-14T23:00:00Z"
        }
        """.formatted(id, id);
  }

  private static void respond(
      com.sun.net.httpserver.HttpExchange exchange,
      int status,
      String response) throws IOException {

    byte[] body = response.getBytes(
        StandardCharsets.UTF_8);

    exchange.getResponseHeaders().set(
        "Content-Type",
        "application/json");

    exchange.sendResponseHeaders(
        status,
        body.length);

    try (var output = exchange.getResponseBody()) {

      output.write(body);
    }
  }
}
