package com.mm.wusd.bridge.resilience;

import java.time.Duration;
import java.util.Objects;

public record ResilienceSettings(
    int slidingWindowSize,
    int minimumCalls,
    float failureRateThreshold,
    float slowCallRateThreshold,
    Duration slowCallDuration,
    Duration openDuration,
    int halfOpenCalls,
    int readAttempts,
    Duration retryInitialDelay,
    int dependencyConcurrency,
    int requestsPerSecond) {

  public ResilienceSettings {

    Objects.requireNonNull(slowCallDuration);
    Objects.requireNonNull(openDuration);
    Objects.requireNonNull(retryInitialDelay);

    if (slidingWindowSize < 1
        || minimumCalls < 1
        || minimumCalls > slidingWindowSize
        || halfOpenCalls < 1
        || readAttempts < 1
        || readAttempts > 5
        || dependencyConcurrency < 1
        || requestsPerSecond < 1) {

      throw new IllegalArgumentException("Invalid resilience limits");
    }

    if (!(failureRateThreshold > 0 && failureRateThreshold <= 100)) {
      throw new IllegalArgumentException("Invalid failure threshold");
    }

    if (!(slowCallRateThreshold > 0 && slowCallRateThreshold <= 100)) {
      throw new IllegalArgumentException("Invalid slow-call threshold");
    }

    requirePositive(slowCallDuration);
    requirePositive(openDuration);
    requirePositive(retryInitialDelay);
  }

  private static void requirePositive(Duration duration) {
    if (duration.isZero() || duration.isNegative()) {
      throw new IllegalArgumentException("Duration must be positive");
    }
  }

  public static ResilienceSettings defaults() {

    return new ResilienceSettings(
        20,
        10,
        50,
        75,
        Duration.ofSeconds(4),
        Duration.ofSeconds(15),
        2,
        2,
        Duration.ofMillis(250),
        8,
        100);
  }
}
