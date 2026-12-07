package com.mm.wusd.bridge.burn;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

@Component
public class CoreBankingPayoutClient {

  private final HttpClient client;
  private final JsonMapper mapper;
  private final URI baseUri;

  public CoreBankingPayoutClient(
    JsonMapper mapper,
    @Value(
      "${wusd.core-banking.payout-url:" +
      "http://127.0.0.1:9095/api/v1/fiat-payouts/}"
    ) String url
  ) {

    this.mapper = mapper;
    this.baseUri = URI.create(url.endsWith("/") ? url : url + "/");

    this.client = HttpClient.newBuilder().connectTimeout(
      Duration.ofSeconds(2)).build();
  }

  public String pay(
    PayoutRepository.PayoutClaim claim
  ) {

    BurnEvent burn = claim.burn();

    Map<String, Object> body = new LinkedHashMap<>();

    body.put("payoutId", claim.payoutId());
    body.put("chainId", burn.chainId());
    body.put("burnId", burn.burnId());
    body.put("transactionHash", burn.transactionHash());
    body.put("payoutReference", burn.payoutReference());
    body.put("bankDestinationToken", claim.bankDestinationToken());
    body.put("amountUnits", burn.amountUnits().toString());

    try {
      String json = mapper.writeValueAsString(body);

      // The payout ID is used as a logical API ID.
      // The banking API must accept its encoded form.
      String encodedId = java.net.URLEncoder.encode(
        claim.payoutId(),
        java.nio.charset.StandardCharsets.UTF_8
      );

      HttpRequest request = HttpRequest.newBuilder(
        baseUri.resolve(encodedId)).timeout(Duration.ofSeconds(5)).header(
        "Content-Type", "application/json").header(
        "Idempotency-Key",
        claim.payoutId()
      ).PUT(HttpRequest.BodyPublishers.ofString(json)).build();

      HttpResponse<String> response = client.send(
        request,
        HttpResponse.BodyHandlers.ofString()
      );

      if (response.statusCode() != 200) {
        throw new IllegalStateException(
          "Payout outcome not confirmed: HTTP " + response.statusCode());
      }

      JsonNode result = mapper.readTree(response.body());

      if (!claim.payoutId().equals(
        result.path("payoutId").asString()) || !"SETTLED".equals(result.path(
        "status").asString()) || !burn.amountUnits().toString().equals(
        result.path("amountUnits").asString())) {

        throw new IllegalStateException("Bank payout response mismatch");
      }

      String receipt = result.path("bankReceiptId").asString();

      if (receipt.isBlank()) {
        throw new IllegalStateException("Bank receipt ID missing");
      }

      return receipt;

    } catch (IOException ex) {
      throw new IllegalStateException("Banking payout outcome unknown", ex);

    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();

      throw new IllegalStateException("Banking payout interrupted", ex);
    }
  }
}
