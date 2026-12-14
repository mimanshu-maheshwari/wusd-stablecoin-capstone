package com.mm.wusd.bridge.audit;

import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import com.mm.wusd.bridge.audit.AuditModel.BankEntry;
import com.mm.wusd.bridge.audit.AuditModel.BankSnapshot;
import com.mm.wusd.bridge.audit.AuditModel.Flow;

@Component
@ConditionalOnProperty(prefix = "wusd.audit", name = "enabled", havingValue = "true")
public final class HttpCoreBankingLedgerEvidence implements CoreBankingLedgerEvidence {

  private static final String SNAPSHOT_PATH = "/internal/v1/audit/ledger-snapshot";

  private final RestClient client;

  public HttpCoreBankingLedgerEvidence(
      @Value("${wusd.audit.bank-url:}") String bankUrl,
      @Value("${wusd.audit.bank-token:}") String token) {

    if (bankUrl == null || bankUrl.isBlank()
        || token == null || token.isBlank()) {
      throw new IllegalStateException(
          "Audit bank endpoint and token required");
    }

    SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();

    factory.setConnectTimeout(Duration.ofSeconds(2));
    factory.setReadTimeout(Duration.ofSeconds(5));

    client = RestClient.builder()
        .baseUrl(bankUrl)
        .requestFactory(factory)
        .defaultHeader(
            HttpHeaders.AUTHORIZATION,
            "Bearer " + token)
        .build();
  }

  @Override
  public BankSnapshot fetchSnapshot(Instant cutoff) {

    String snapshotId = null;
    Instant closedThrough = null;
    Integer expectedCount = null;

    String cursor = null;

    List<BankEntry> entries = new ArrayList<>();
    Set<String> seenCursors = new HashSet<>();

    for (int pageNumber = 0; pageNumber < 10_000; pageNumber++) {

      String pageCursor = cursor;

      Map<?, ?> page = client.get()
          .uri(builder -> {
            builder.path(SNAPSHOT_PATH)
                .queryParam(
                    "asOf",
                    cutoff.toString());

            if (pageCursor != null) {
              builder.queryParam(
                  "cursor",
                  pageCursor);
            }

            return builder.build();
          })
          .retrieve()
          .body(Map.class);

      if (page == null) {
        throw new IllegalStateException("Empty bank audit response");
      }

      String currentId = string(page, "snapshotId");

      Instant currentWatermark = Instant.parse(string(page, "closedThrough"));

      int currentCount = Integer.parseInt(page.get("totalEntries").toString());

      if (currentCount < 0) {
        throw new IllegalStateException("Negative bank entry count");
      }

      if (snapshotId == null) {
        snapshotId = currentId;
        closedThrough = currentWatermark;
        expectedCount = currentCount;
      } else if (!snapshotId.equals(currentId)
          || !closedThrough.equals(currentWatermark)
          || expectedCount.intValue() != currentCount) {

        throw new IllegalStateException(
            "Bank snapshot changed during pagination");
      }

      Object rows = page.get("entries");

      if (!(rows instanceof List<?> list)) {
        throw new IllegalStateException("Missing bank entries array");
      }

      for (Object row : list) {
        if (!(row instanceof Map<?, ?> entry)) {
          throw new IllegalStateException("Invalid bank entry");
        }

        entries.add(new BankEntry(
            string(entry, "ledgerEntryId"),
            Flow.valueOf(string(entry, "flow")),
            string(entry, "eventKey"),
            string(entry, "wallet"),
            optional(entry, "payoutReference"),
            new BigInteger(string(entry, "amountUnits")),
            string(entry, "postingKind"),
            string(entry, "currency"),
            Instant.parse(string(entry, "postedAt"))));
      }

      Object next = page.get("nextCursor");

      cursor = next == null
          ? null
          : next.toString();

      if (cursor == null) {
        if (entries.size() != expectedCount) {
          throw new IllegalStateException(
              "Bank snapshot count mismatch");
        }

        return new BankSnapshot(
            snapshotId,
            closedThrough,
            entries);
      }

      if (cursor.isBlank()
          || !seenCursors.add(cursor)) {
        throw new IllegalStateException(
            "Invalid bank pagination cursor");
      }
    }

    throw new IllegalStateException(
        "Bank snapshot exceeded maximum page count");
  }

  private static String string(
      Map<?, ?> value,
      String field) {

    Object result = value.get(field);

    if (!(result instanceof String text)
        || text.isBlank()) {
      throw new IllegalStateException(
          "Missing bank field: " + field);
    }

    return text;
  }

  private static String optional(
      Map<?, ?> value,
      String field) {

    Object result = value.get(field);

    return result == null
        ? null
        : result.toString();
  }
}
