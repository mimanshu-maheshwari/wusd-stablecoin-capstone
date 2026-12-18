package com.mm.wusd.bridge.resilience;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import java.util.concurrent.atomic.AtomicInteger;

import com.mm.wusd.bridge.concurrency.Workload;
import com.mm.wusd.bridge.concurrency.WorkloadExecutors;
import com.mm.wusd.bridge.concurrency.WorkloadLimits;

import org.junit.jupiter.api.Test;

class DurableWorkDispatcherTest {

  @Test
  void saturatedExecutorDoesNotClaimMoreWork() throws Exception {

    WorkloadLimits limits = new WorkloadLimits(
        1,
        1,
        1,
        1,
        Duration.ofSeconds(5));

    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);

    AtomicInteger claims = new AtomicInteger();

    try (var executors = new WorkloadExecutors(limits)) {
      var dispatcher = new DurableWorkDispatcher(executors);

      try {
        int accepted = dispatcher.dispatch(
            Workload.MINT,
            10,
            () -> {
              claims.incrementAndGet();
              started.countDown();
              release.await(10, TimeUnit.SECONDS);
              return null;
            });

        assertEquals(1, accepted);
        assertTrue(started.await(5, TimeUnit.SECONDS));

        int rejected = dispatcher.dispatch(
            Workload.MINT,
            10,
            () -> {
              claims.incrementAndGet();
              return null;
            });

        assertEquals(0, rejected);

        assertEquals(1, claims.get());

      } finally {
        release.countDown();
      }
    }
  }

  @Test
  void workerClaimRunsOnVirtualThread() throws Exception {
    WorkloadLimits limits = new WorkloadLimits(
        1,
        1,
        1,
        1,
        Duration.ofSeconds(5));

    try (var executors = new WorkloadExecutors(limits)) {

      var dispatcher = new DurableWorkDispatcher(
          executors);

      var result = new java.util.concurrent.CompletableFuture<Boolean>();

      dispatcher.dispatch(

          Workload.PAYOUT,

          1,

          () -> {

            result.complete(

                Thread.currentThread()
                    .isVirtual());

            return null;
          });

      assertTrue(
          result.get(
              5,
              TimeUnit.SECONDS));
    }
  }
}
