package com.mm.wusd.bridge.concurrency;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

class JavaConcurrencyFundamentalsTest {

  @Test
  void platformThreadIsNotVirtual()
      throws Exception {

    var result = new AtomicInteger();

    Thread thread = Thread.ofPlatform()
        .start(() -> {
          result.set(Thread.currentThread().isVirtual() ? 1 : 0);
        });

    thread.join();

    assertEquals(0, result.get());
  }

  @Test
  void virtualThreadReportsVirtual() throws Exception {

    var result = new AtomicInteger();

    Thread thread = Thread.ofVirtual()
        .start(() -> {
          result.set(
              Thread.currentThread().isVirtual() ? 1 : 0);
        });

    thread.join();

    assertEquals(1, result.get());
  }

  @Test
  void joinEstablishesVisibility() throws Exception {

    int[] result = new int[1];

    Thread worker = Thread.startVirtualThread(() -> {

      result[0] = 250;
    });

    worker.join();

    assertEquals(250, result[0]);
  }

  @Test
  void readModifyWriteCanLoseAnUpdate() throws Exception {

    int[] counter = { 0 };

    CyclicBarrier barrier = new CyclicBarrier(2);

    try (var executor = Executors.newFixedThreadPool(2)) {
      var first = executor.submit(() -> {
        int current = counter[0];
        barrier.await(5, TimeUnit.SECONDS);
        counter[0] = current + 1;
        return null;
      });

      var second = executor.submit(() -> {
        int current = counter[0];
        barrier.await(5, TimeUnit.SECONDS);
        counter[0] = current + 1;
        return null;
      });

      first.get(10, TimeUnit.SECONDS);

      second.get(10, TimeUnit.SECONDS);
    }

    assertEquals(1, counter[0]);
  }

  @Test
  void atomicIncrementDoesNotLoseUpdates() throws Exception {

    AtomicInteger counter = new AtomicInteger();
    CountDownLatch start = new CountDownLatch(1);
    try (var executor = Executors.newFixedThreadPool(2)) {
      var first = executor.submit(() -> {
        start.await();
        for (int i = 0; i < 10_000; i++) {
          counter.incrementAndGet();
        }

        return null;
      });

      var second = executor.submit(() -> {
        start.await();
        for (int i = 0; i < 10_000; i++) {
          counter.incrementAndGet();
        }

        return null;
      });

      start.countDown();
      first.get(10, TimeUnit.SECONDS);
      second.get(10, TimeUnit.SECONDS);
    }

    assertEquals(20_000, counter.get());
  }
}
