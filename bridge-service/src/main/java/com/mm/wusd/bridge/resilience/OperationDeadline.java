package com.mm.wusd.bridge.resilience;

import java.time.Duration;
import java.util.Objects;

public final class OperationDeadline {

  private final long startedAt;
  private final long budgetNanos;

  private OperationDeadline(Duration budget) {

    Objects.requireNonNull(budget);

    if (budget.isNegative() || budget.isZero()) {
      throw new IllegalArgumentException("Deadline budget must be positive");
    }

    this.startedAt = System.nanoTime();
    this.budgetNanos = budget.toNanos();
  }

  public static OperationDeadline after(Duration budget) {
    return new OperationDeadline(budget);
  }

  public Duration remaining() {
    long elapsed = System.nanoTime() - startedAt;

    return Duration.ofNanos(Math.max(0, budgetNanos - elapsed));
  }

  public boolean expired() {
    return remaining().isZero();
  }

  public void requireRemaining() {
    if (expired()) {
      throw new DependencyFailure(FailureKind.DEADLINE_EXCEEDED, "Operation deadline exceeded");
    }
  }

  public Duration limit(Duration requestedTimeout) {
    Objects.requireNonNull(requestedTimeout);
    if (requestedTimeout.isNegative() || requestedTimeout.isZero()) {
      throw new IllegalArgumentException("Request timeout must be positive");
    }

    requireRemaining();
    Duration remaining = remaining();

    return requestedTimeout.compareTo(remaining) <= 0
        ? requestedTimeout
        : remaining;
  }
}
