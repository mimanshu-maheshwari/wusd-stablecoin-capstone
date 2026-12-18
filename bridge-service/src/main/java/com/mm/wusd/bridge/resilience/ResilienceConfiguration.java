package com.mm.wusd.bridge.resilience;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.github.resilience4j.micrometer.tagged.TaggedBulkheadMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedRateLimiterMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedRetryMetrics;
import io.micrometer.core.instrument.MeterRegistry;

@Configuration(proxyBeanMethods = false)

@ConditionalOnProperty(prefix = "wusd.resilience", name = "enabled", havingValue = "true", matchIfMissing = false)

public class ResilienceConfiguration {

  @Bean
  ResilienceSettings resilienceSettings(

      @Value("${wusd.resilience.window-size:20}") int window,

      @Value("${wusd.resilience.minimum-calls:10}") int minimumCalls,

      @Value("${wusd.resilience.failure-rate:50}") float failureRate,

      @Value("${wusd.resilience.slow-call-rate:75}") float slowRate,

      @Value("${wusd.resilience.slow-call-seconds:4}") long slowSeconds,

      @Value("${wusd.resilience.open-seconds:15}") long openSeconds,

      @Value("${wusd.resilience.half-open-calls:2}") int halfOpenCalls,

      @Value("${wusd.resilience.read-attempts:2}") int attempts,

      @Value("${wusd.resilience.retry-delay-ms:250}") long retryDelay,

      @Value("${wusd.resilience.dependency-concurrency:8}") int concurrency,

      @Value("${wusd.resilience.requests-per-second:100}") int rate

  ) {

    return new ResilienceSettings(

        window,

        minimumCalls,

        failureRate,

        slowRate,

        Duration.ofSeconds(slowSeconds),

        Duration.ofSeconds(openSeconds),

        halfOpenCalls,

        attempts,

        Duration.ofMillis(retryDelay),

        concurrency,

        rate);
  }

  @Bean
  DependencyPolicies dependencyPolicies(
      ResilienceSettings settings,
      MeterRegistry registry) {

    DependencyPolicies policies = new DependencyPolicies(settings);

    TaggedCircuitBreakerMetrics
        .ofCircuitBreakerRegistry(
            policies.circuitBreakers())
        .bindTo(registry);

    TaggedBulkheadMetrics
        .ofBulkheadRegistry(
            policies.bulkheads())
        .bindTo(registry);

    TaggedRetryMetrics
        .ofRetryRegistry(
            policies.retries())
        .bindTo(registry);

    TaggedRateLimiterMetrics
        .ofRateLimiterRegistry(
            policies.rateLimiters())
        .bindTo(registry);

    return policies;
  }

  @Bean
  DependencyExecutor dependencyExecutor(
      DependencyPolicies policies) {

    return new DependencyExecutor(policies);
  }
}
