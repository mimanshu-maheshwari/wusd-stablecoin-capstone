package com.mm.wusd.bridge.resilience;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import io.github.resilience4j.timelimiter.TimeLimiter;

import io.github.resilience4j.timelimiter.TimeLimiterConfig;

import org.junit.jupiter.api.Test;

class TimeLimiterLabTest {

  @Test
  void callerTimeoutDoesNotGuaranteeTaskStopped()
      throws Exception {

    CountDownLatch started = new CountDownLatch(1);

    CountDownLatch release = new CountDownLatch(1);

    CountDownLatch completed = new CountDownLatch(1);

    TimeLimiter limiter = TimeLimiter.of(

        TimeLimiterConfig.custom()

            .timeoutDuration(
                Duration.ofMillis(200))

            .cancelRunningFuture(false)

            .build());

    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {

      var future = executor.submit(() -> {

        started.countDown();

        release.await(
            10,
            TimeUnit.SECONDS);

        completed.countDown();

        return "DONE";
      });

      try {

        assertTrue(
            started.await(
                5,
                TimeUnit.SECONDS));

        assertThrows(

            TimeoutException.class,

            () -> limiter.executeFutureSupplier(
                () -> future));

        assertFalse(
            future.isDone());

      } finally {

        release.countDown();
      }

      assertTrue(
          completed.await(
              5,
              TimeUnit.SECONDS));
    }
  }
}
