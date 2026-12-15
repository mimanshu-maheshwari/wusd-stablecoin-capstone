package com.mm.wusd.bridge.concurrency;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

class BoundedExecutorTest {

  @Test
  void executesOnVirtualThread()
      throws Exception {

    try (var executor = executor(1)) {

      var future = executor.trySubmit(
          () -> Thread.currentThread()
              .isVirtual())
          .orElseThrow();

      assertTrue(
          future.get(
              5,
              TimeUnit.SECONDS));
    }
  }

  @Test
  void rejectsWorkWhenCapacityIsExhausted()
      throws Exception {

    CountDownLatch started = new CountDownLatch(2);

    CountDownLatch release = new CountDownLatch(1);

    try (var executor = executor(2)) {

      try {

        var first = executor.trySubmit(() -> {

          started.countDown();

          release.await();

          return 1;

        }).orElseThrow();

        var second = executor.trySubmit(() -> {

          started.countDown();

          release.await();

          return 2;

        }).orElseThrow();

        assertTrue(
            started.await(
                5,
                TimeUnit.SECONDS));

        assertEquals(
            2,
            executor.inFlight());

        assertEquals(
            0,
            executor.availableCapacity());

        assertTrue(
            executor.trySubmit(
                () -> 3).isEmpty());

        release.countDown();

        assertEquals(
            1,
            first.get(
                5,
                TimeUnit.SECONDS));

        assertEquals(
            2,
            second.get(
                5,
                TimeUnit.SECONDS));

        assertEquals(
            2,
            executor.availableCapacity());

      } finally {

        release.countDown();
      }
    }
  }

  @Test
  void failedTaskReleasesItsPermit()
      throws Exception {

    try (var executor = executor(1)) {

      var failure = executor.trySubmit(() -> {

        throw new IllegalStateException(
            "Injected RPC failure");

      }).orElseThrow();

      ExecutionException exception = assertThrows(
          ExecutionException.class,

          () -> failure.get(
              5,
              TimeUnit.SECONDS));

      assertInstanceOf(
          IllegalStateException.class,
          exception.getCause());

      assertEquals(
          1,
          executor.availableCapacity());

      var recovery = executor.trySubmit(
          () -> "RECOVERED").orElseThrow();

      assertEquals(
          "RECOVERED",
          recovery.get(
              5,
              TimeUnit.SECONDS));
    }
  }

  @Test
  void cancellationDoesNotReleaseRunningTaskPermit()
      throws Exception {

    CountDownLatch started = new CountDownLatch(1);

    CountDownLatch release = new CountDownLatch(1);

    try (var executor = executor(1)) {

      try {

        var result = executor.trySubmit(() -> {

          started.countDown();

          release.await();

          return "DONE";

        }).orElseThrow();

        assertTrue(
            started.await(
                5,
                TimeUnit.SECONDS));

        assertTrue(
            result.cancel(true));

        assertEquals(
            0,
            executor.availableCapacity());

        assertTrue(
            executor.trySubmit(
                () -> "ANOTHER").isEmpty());

      } finally {

        release.countDown();
      }
    }
  }

  @Test
  void closedExecutorRejectsAdditionalWork() {

    var executor = executor(2);

    executor.close();

    assertFalse(
        executor.isAccepting());

    assertTrue(
        executor.trySubmit(
            () -> "unexpected").isEmpty());
  }

  @Test
  void metricsDistinguishFailureAndRejection()
      throws Exception {

    try (var executor = executor(1)) {

      var failure = executor.trySubmit(() -> {

        throw new IllegalArgumentException(
            "Failure");

      }).orElseThrow();

      assertThrows(
          ExecutionException.class,

          () -> failure.get(
              5,
              TimeUnit.SECONDS));

      var success = executor.trySubmit(
          () -> "SUCCESS").orElseThrow();

      success.get(
          5,
          TimeUnit.SECONDS);

      var metrics = executor.metrics();

      assertEquals(
          2,
          metrics.accepted());

      assertEquals(
          1,
          metrics.failed());

      assertEquals(
          1,
          metrics.completed());
    }
  }

  private BoundedExecutor executor(
      int capacity) {

    return new BoundedExecutor(
        "test-worker",
        capacity,
        Duration.ofSeconds(5));
  }
}
