package com.mm.wusd.bridge.concurrency;

import java.time.Duration;
import java.util.Objects;

public record WorkloadLimits(
    int mint,
    int burn,
    int payout,
    int audit,
    Duration shutdownTimeout) {

  public WorkloadLimits {

    validate("mint", mint);

    validate("burn", burn);

    validate("payout", payout);

    validate("audit", audit);

    Objects.requireNonNull(
        shutdownTimeout);

    if (shutdownTimeout.isNegative()
        || shutdownTimeout.isZero()) {

      throw new IllegalArgumentException(
          "Shutdown timeout must be positive");
    }
  }

  public int limitFor(Workload workload) {

    return switch (workload) {
      case MINT -> mint;
      case BURN -> burn;
      case PAYOUT -> payout;
      case AUDIT -> audit;
    };
  }

  private static void validate(
      String workload,
      int limit) {

    if (limit < 1 || limit > 1024) {

      throw new IllegalArgumentException(
          "Invalid limit for "
              + workload
              + ": "
              + limit);
    }
  }
}
