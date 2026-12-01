package com.mm.wusd.bridge.settlement;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

@Component
public class CoreBankingSettlementClient {

  private final HttpClient http;
  private final JsonMapper mapper;
  private final URI baseUri;

  public CoreBankingSettlementClient(
    JsonMapper mapper,
    @Value("${wusd.core-banking.url:http://localhost:9095}")
    String baseUrl
  ) {

    this.mapper = mapper;
    this.baseUri = URI.create(baseUrl);

    this.http = HttpClient.newBuilder()
                          .connectTimeout(Duration.ofSeconds(2))
                          .build();
  }

  public void acknowledge(SettlementNotice notice) {

    Map<String, Object> payload = Map.of(
      "depositId", notice.depositId(),
      "chainId", notice.chainId(),
      "transactionHash", notice.transactionHash(),
      "contractAddress", notice.contractAddress(),
      "depositKey", notice.depositKey(),
      "recipient", notice.recipient(),
      "amountUnits", notice.amountUnits().toString()
    );

    try {
      String body = mapper.writeValueAsString(payload);

      String path =
        "/api/v1/mint-settlements/"
        + URLEncoder.encode(
          notice.depositId(),
          StandardCharsets.UTF_8
        );

      HttpRequest request = HttpRequest
        .newBuilder(baseUri.resolve(path))
        .timeout(Duration.ofSeconds(5))
        .header("Content-Type", "application/json")
        .header(
          "Idempotency-Key",
          notice.idempotencyKey()
        )
        .PUT(HttpRequest.BodyPublishers.ofString(body))
        .build();

      HttpResponse<String> response = http.send(
        request,
        HttpResponse.BodyHandlers.ofString()
      );

      int status = response.statusCode();

      if (status < 200 || status >= 300) {
        throw new IllegalStateException(
          "Core Banking acknowledgment not confirmed"
          + "; HTTP status=" + status
        );
      }

      // API contract: 2xx means durable acceptance
      // of the matching idempotent settlement.
    } catch (IOException ex) {
      throw new IllegalStateException(
        "Core Banking acknowledgment outcome unknown",
        ex
      );
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(
        "Core Banking acknowledgment interrupted",
        ex
      );
    }
  }
}

