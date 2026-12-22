package com.mm.wusd.bridge.burn;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

import com.mm.wusd.bridge.resilience.Dependency;
import com.mm.wusd.bridge.resilience.DependencyExecutor;
import com.mm.wusd.bridge.resilience.ResilientHttp;

import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public class CoreBankingPayoutClient {

  private final ResilientHttp http;
  private final JsonMapper mapper;
  private final URI baseUri;
  private final String operationToken;

  public CoreBankingPayoutClient(JsonMapper mapper, String url) {
    this(mapper, url, "", new ResilientHttp(null, Duration.ofSeconds(2), Duration.ofSeconds(5)));
  }

  @Autowired
  public CoreBankingPayoutClient(JsonMapper mapper,
      @Value("${wusd.core-banking.payout-url:http://127.0.0.1:9095/api/v1/fiat-payouts/}") String url,
      @Value("${wusd.core-banking.operation-token:}") String operationToken,
      @Value("${wusd.resilience.timeouts.bank-connect-ms:2000}") long connectMs,
      @Value("${wusd.resilience.timeouts.bank-request-ms:7000}") long requestMs,
      ObjectProvider<DependencyExecutor> executor, ObjectProvider<MeterRegistry> meters) {

    this(mapper, url, operationToken,
        new ResilientHttp(executor.getIfAvailable(), Duration.ofMillis(connectMs), Duration.ofMillis(requestMs),
            meters.getIfAvailable()));
  }

  private CoreBankingPayoutClient(JsonMapper mapper, String url, String operationToken, ResilientHttp http) {
    this.mapper = mapper;
    this.baseUri = URI.create(url.endsWith("/") ? url : url + "/");
    this.operationToken = operationToken;
    this.http = http;
  }

  public String pay(PayoutRepository.PayoutClaim claim) {
    BurnEvent burn = claim.burn();

    String json = mapper.writeValueAsString(Map.of("burnId", burn.burnId(), "payoutReference", burn.payoutReference(),
        "wallet", burn.wallet(), "amountUnits", burn.amountUnits()));

    String encodedId = URLEncoder.encode(claim.payoutId(), StandardCharsets.UTF_8);

    return http.execute(Dependency.BANK_PAYOUT, false, timeout -> {
      var builder = HttpRequest.newBuilder(baseUri.resolve(encodedId)).timeout(timeout)
          .header("Content-Type", "application/json").header("Idempotency-Key", claim.payoutId());

      if (!operationToken.isBlank()) {
        builder.header("Authorization", "Bearer " + operationToken);
      }

      var response = http.send(builder.PUT(HttpRequest.BodyPublishers.ofString(json)).build());

      if (response.statusCode() != 200) {
        throw ResilientHttp.unexpectedStatus(response.statusCode());
      }

      JsonNode result = mapper.readTree(response.body());

      if (!claim.payoutId().equals(result.path("payoutId").asString())
          || !"SETTLED".equals(result.path("status").asString())
          || !burn.amountUnits().toString().equals(result.path("amountUnits").asString())) {
        throw new IllegalStateException("Bank payout response mismatch");
      }

      String receipt = result.path("bankReceiptId").asString();

      if (receipt.isBlank()) {
        throw new IllegalStateException("Bank receipt ID missing");
      }

      return receipt;
    });
  }
}
