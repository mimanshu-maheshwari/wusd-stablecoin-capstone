package com.mm.wusd.telemetry;

import java.io.IOException;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.micrometer.core.instrument.config.MeterFilter;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;

@AutoConfiguration
@EnableScheduling
@ConditionalOnProperty(prefix = "wusd.observability", name = "enabled", havingValue = "true")
public class TelemetryConfiguration {

  private static final Set<String> SAFE_URIS = Set.of(
      "/api/v1/fiat-deposits", "/api/v1/fiat-payouts/{payoutId}", "/api/v1/mint-settlements/{depositId}",
      "/api/v1/payout-authorizations", "/internal/v1/audit/ledger-snapshot", "/api/v1/deposits",
      "/api/v1/deposits/{depositId}",
      "/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness", "/actuator/prometheus",
      "/actuator/metrics/{requiredMetricName}");

  private static final Set<String> SENSITIVE_TAGS = Set.of(
      "depositid", "userid", "transactionhash", "wallet", "walletaddress", "payoutid", "burnid", "authorization",
      "token", "bankreceiptid", "bankdestinationtoken", "privatekey", "idempotencykey", "url", "httpurl", "payload");

  @Bean
  MeterFilter safeUriTags() {
    return MeterFilter.replaceTagValues("uri", uri -> SAFE_URIS.contains(uri) ? uri : "other");
  }

  @Bean
  MeterFilter sensitiveTagGuard() {
    return MeterFilter.deny(id -> id.getTags().stream()
        .anyMatch(tag -> SENSITIVE_TAGS
            .contains(tag.getKey().toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]", ""))));
  }

  @Bean
  @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
  SafeHttpTraceFilter safeHttpTraceFilter() {
    return new SafeHttpTraceFilter();
  }

  @Bean
  MeterBinder cgroupMetrics() {
    return new CgroupMetrics();
  }

  @Bean
  @ConditionalOnProperty(prefix = "wusd.observability.ledger", name = "enabled", havingValue = "true")
  LedgerSampler ledgerSampler(JdbcTemplate jdbc, PlatformTransactionManager manager, MeterRegistry meters,
      @Value("classpath:observability/ledger.sql") Resource sql,
      @Value("${wusd.observability.ledger.measures}") String measures) throws IOException {

    Set<String> names = Arrays.stream(measures.split(",")).map(String::trim).filter(name -> !name.isEmpty())
        .collect(Collectors.toUnmodifiableSet());

    return new LedgerSampler(jdbc, manager, meters, sql, names);
  }
}
