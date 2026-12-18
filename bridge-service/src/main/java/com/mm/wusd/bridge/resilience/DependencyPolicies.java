package com.mm.wusd.bridge.resilience;

import java.time.Duration;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;

import io.github.resilience4j.core.IntervalFunction;

import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.github.resilience4j.ratelimiter.RateLimiterRegistry;

import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class DependencyPolicies {

  private static final Logger LOG = LoggerFactory.getLogger(DependencyPolicies.class);

  private final CircuitBreakerRegistry circuitBreakers;

  private final BulkheadRegistry bulkheads;

  private final RetryRegistry retries;

  private final RateLimiterRegistry rateLimiters;

  private final Map<Dependency, Policy> policies;

  public DependencyPolicies(ResilienceSettings settings) {

    CircuitBreakerConfig circuitConfig = CircuitBreakerConfig.custom()
        .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
        .slidingWindowSize(settings.slidingWindowSize())
        .minimumNumberOfCalls(settings.minimumCalls())
        .failureRateThreshold(settings.failureRateThreshold())
        .slowCallRateThreshold(settings.slowCallRateThreshold())
        .slowCallDurationThreshold(settings.slowCallDuration())
        .waitDurationInOpenState(settings.openDuration())
        .permittedNumberOfCallsInHalfOpenState(settings.halfOpenCalls())
        .recordException(FailureClassifier::recordBreakerFailure)
        .ignoreException(FailureClassifier::ignoreBreakerFailure)
        .automaticTransitionFromOpenToHalfOpenEnabled(false)
        .build();

    BulkheadConfig bulkheadConfig = BulkheadConfig.custom()
        .maxConcurrentCalls(settings.dependencyConcurrency())
        .maxWaitDuration(Duration.ZERO)
        .build();

    RateLimiterConfig rateConfig = RateLimiterConfig.custom()
        .limitForPeriod(settings.requestsPerSecond())
        .limitRefreshPeriod(Duration.ofSeconds(1))
        .timeoutDuration(Duration.ZERO)
        .build();

    RetryConfig retryConfig = RetryConfig.custom()
        .maxAttempts(settings.readAttempts())
        .intervalFunction(IntervalFunction.ofExponentialRandomBackoff(
            settings
                .retryInitialDelay()
                .toMillis(),
            2.0,
            0.5))
        .retryOnException(FailureClassifier::retryableRead)
        .build();

    circuitBreakers = CircuitBreakerRegistry.of(circuitConfig);
    bulkheads = BulkheadRegistry.of(bulkheadConfig);
    retries = RetryRegistry.of(retryConfig);
    rateLimiters = RateLimiterRegistry.of(rateConfig);

    EnumMap<Dependency, Policy> created = new EnumMap<>(Dependency.class);

    for (Dependency dependency : Dependency.values()) {
      String name = dependency.name().toLowerCase(Locale.ROOT);
      CircuitBreaker breaker = circuitBreakers.circuitBreaker(name);

      breaker.getEventPublisher().onStateTransition(event -> {
        LOG.warn("Dependency circuit {}: {}", name, event.getStateTransition());
      });

      created.put(dependency,
          new Policy(
              breaker,
              bulkheads.bulkhead(name),
              retries.retry(name),
              rateLimiters.rateLimiter(name)));
    }

    policies = Map.copyOf(created);
  }

  public Policy policy(Dependency dependency) {
    return policies.get(dependency);
  }

  public CircuitBreakerRegistry circuitBreakers() {
    return circuitBreakers;
  }

  public BulkheadRegistry bulkheads() {
    return bulkheads;
  }

  public RetryRegistry retries() {
    return retries;
  }

  public RateLimiterRegistry rateLimiters() {
    return rateLimiters;
  }

  public record Policy(
      CircuitBreaker breaker,
      Bulkhead bulkhead,
      Retry retry,
      RateLimiter rateLimiter) {
  }
}
