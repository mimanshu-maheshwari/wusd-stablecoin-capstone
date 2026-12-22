package com.mm.wusd.bridge.settlement;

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

import tools.jackson.databind.json.JsonMapper;

@Component
public class CoreBankingSettlementClient {

  private final ResilientHttp http;
  private final JsonMapper mapper;
  private final URI baseUri;
  private final String operationToken;

  public CoreBankingSettlementClient(JsonMapper mapper, String baseUrl) {
    this(mapper, baseUrl, "", new ResilientHttp(null, Duration.ofSeconds(2), Duration.ofSeconds(5)));
  }

  @Autowired
  public CoreBankingSettlementClient(JsonMapper mapper,
      @Value("${wusd.core-banking.url:http://localhost:9095}") String baseUrl,
      @Value("${wusd.core-banking.operation-token:}") String operationToken,
      @Value("${wusd.resilience.timeouts.bank-connect-ms:2000}") long connectMs,
      @Value("${wusd.resilience.timeouts.bank-request-ms:7000}") long requestMs,
      ObjectProvider<DependencyExecutor> executor,
      ObjectProvider<MeterRegistry> meters) {

    this(mapper, baseUrl, operationToken,
        new ResilientHttp(executor.getIfAvailable(), Duration.ofMillis(connectMs), Duration.ofMillis(requestMs),
            meters.getIfAvailable()));
  }

  private CoreBankingSettlementClient(JsonMapper mapper, String baseUrl, String operationToken, ResilientHttp http) {
    this.mapper = mapper;
    this.baseUri = URI.create(baseUrl);
    this.operationToken = operationToken;
    this.http = http;
  }

  public void acknowledge(SettlementNotice notice) {
    String body = mapper.writeValueAsString(Map.of("depositId", notice.depositId(), "chainId", notice.chainId(),
        "transactionHash", notice.transactionHash(),
        "contractAddress", notice.contractAddress(), "depositKey", notice.depositKey(), "recipient", notice.recipient(),
        "amountUnits", notice.amountUnits()));

    String path = "/api/v1/mint-settlements/" + URLEncoder.encode(notice.depositId(), StandardCharsets.UTF_8);

    http.execute(Dependency.BANK_SETTLEMENT_NOTICE, false, timeout -> {
      var builder = HttpRequest.newBuilder(baseUri.resolve(path)).timeout(timeout)
          .header("Content-Type", "application/json").header("Idempotency-Key", notice.idempotencyKey());

      if (!operationToken.isBlank()) {
        builder.header("Authorization", "Bearer " + operationToken);
      }

      var response = http.send(builder.PUT(HttpRequest.BodyPublishers.ofString(body)).build());

      if (response.statusCode() < 200 || response.statusCode() >= 300) {
        throw ResilientHttp.unexpectedStatus(response.statusCode());
      }

      return null;
    });
  }
}
