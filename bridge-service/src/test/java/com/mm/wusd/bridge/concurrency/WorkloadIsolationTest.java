package com.mm.wusd.bridge.concurrency;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

class WorkloadIsolationTest {

  @Test
  void exhaustedMintCapacityDoesNotBlockPayout()
      throws Exception {

    WorkloadLimits limits = new WorkloadLimits(
        2,
        1,
        1,
        1,
        Duration.ofSeconds(5));

    CountDownLatch mintStarted = new CountDownLatch(2);

    CountDownLatch mintRelease = new CountDownLatch(1);

    try (var executors = new WorkloadExecutors(limits)) {

      try {

        for (int i = 0; i < 2; i++) {

          assertTrue(
              executors.trySubmit(
                  Workload.MINT,

                  () -> {

                    mintStarted.countDown();

                    mintRelease.await();

                    return "MINT";
                  }

              ).isPresent());
        }

        assertTrue(
            mintStarted.await(
                5,
                TimeUnit.SECONDS));

        assertTrue(
            executors.trySubmit(
                Workload.MINT,
                () -> "EXCESS").isEmpty());

        var payout = executors.trySubmit(
            Workload.PAYOUT,
            () -> "PAYOUT").orElseThrow();

        assertEquals(
            "PAYOUT",
            payout.get(
                5,
                TimeUnit.SECONDS));

        var audit = executors.trySubmit(
            Workload.AUDIT,
            () -> "AUDIT").orElseThrow();

        assertEquals(
            "AUDIT",
            audit.get(
                5,
                TimeUnit.SECONDS));

      } finally {

        mintRelease.countDown();
      }
    }
  }

  @Test
  void eachWorkloadHasItsOwnCapacity() {

    WorkloadLimits limits = new WorkloadLimits(
        16,
        4,
        8,
        2,
        Duration.ofSeconds(5));

    try (var executors = new WorkloadExecutors(limits)) {

      assertEquals(
          16,
          executors.availableCapacity(
              Workload.MINT));

      assertEquals(
          4,
          executors.availableCapacity(
              Workload.BURN));

      assertEquals(
          8,
          executors.availableCapacity(
              Workload.PAYOUT));

      assertEquals(
          2,
          executors.availableCapacity(
              Workload.AUDIT));
    }
  }
}
