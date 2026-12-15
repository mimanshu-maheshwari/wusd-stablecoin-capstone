package com.mm.wusd.e2e;

import java.time.Duration;
import java.util.Objects;
import java.util.function.BooleanSupplier;

public final class Eventually {

  private Eventually() {
  }

  public static void await(
      String description,
      Duration timeout,
      BooleanSupplier condition) {

    Objects.requireNonNull(condition);

    long deadline = System.nanoTime()
        + timeout.toNanos();

    RuntimeException lastException = null;

    while (System.nanoTime() < deadline) {

      try {

        if (condition.getAsBoolean()) {

          return;
        }

      } catch (RuntimeException exception) {

        lastException = exception;
      }

      try {

        Thread.sleep(200);

      } catch (InterruptedException exception) {

        Thread.currentThread().interrupt();

        throw new AssertionError(
            "Interrupted while waiting for "
                + description,
            exception);
      }
    }

    throw new AssertionError(
        "Timed out waiting for "
            + description,
        lastException);
  }
}
