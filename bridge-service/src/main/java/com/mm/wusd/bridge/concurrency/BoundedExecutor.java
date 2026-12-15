package com.mm.wusd.bridge.concurrency;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

public final class BoundedExecutor implements AutoCloseable {

  private final ExecutorService executor;

  private final Semaphore permits;

  private final int capacity;

  private final Duration shutdownTimeout;

  private final AtomicBoolean accepting = new AtomicBoolean(true);

  private final AtomicInteger inFlight = new AtomicInteger();

  private final LongAdder accepted = new LongAdder();

  private final LongAdder rejected = new LongAdder();

  private final LongAdder completed = new LongAdder();

  private final LongAdder failed = new LongAdder();

  public BoundedExecutor(
      String name,
      int capacity,
      Duration shutdownTimeout) {

    Objects.requireNonNull(name);

    Objects.requireNonNull(
        shutdownTimeout);

    if (capacity <= 0) {

      throw new IllegalArgumentException(
          "Capacity must be positive");
    }

    if (shutdownTimeout.isNegative()
        || shutdownTimeout.isZero()) {

      throw new IllegalArgumentException(
          "Invalid shutdown timeout");
    }

    this.capacity = capacity;

    this.shutdownTimeout = shutdownTimeout;

    this.permits = new Semaphore(capacity);

    this.executor = Executors.newThreadPerTaskExecutor(
        Thread.ofVirtual()
            .name(name + "-", 0)
            .factory());
  }

  public <T> Optional<CompletableFuture<T>> trySubmit(
      Callable<T> task) {

    Objects.requireNonNull(task);

    if (!accepting.get()) {

      rejected.increment();

      return Optional.empty();
    }

    if (!permits.tryAcquire()) {

      rejected.increment();

      return Optional.empty();
    }

    if (!accepting.get()) {

      permits.release();

      rejected.increment();

      return Optional.empty();
    }

    CompletableFuture<T> result = new CompletableFuture<>();

    inFlight.incrementAndGet();

    try {

      executor.execute(() -> {

        T value = null;

        Throwable failure = null;

        try {

          value = task.call();

          completed.increment();

        } catch (Throwable exception) {

          failure = exception;

          failed.increment();

          if (exception instanceof InterruptedException) {

            Thread.currentThread()
                .interrupt();
          }

        } finally {

          inFlight.decrementAndGet();

          permits.release();
        }

        if (failure == null) {

          result.complete(value);

        } else {

          result.completeExceptionally(
              failure);
        }

        if (failure instanceof Error error) {

          throw error;
        }
      });

      accepted.increment();

      return Optional.of(result);

    } catch (RejectedExecutionException exception) {

      inFlight.decrementAndGet();

      permits.release();

      rejected.increment();

      return Optional.empty();

    } catch (RuntimeException | Error exception) {

      inFlight.decrementAndGet();

      permits.release();

      throw exception;
    }
  }

  public int capacity() {

    return capacity;
  }

  public int availableCapacity() {

    return permits.availablePermits();
  }

  public int inFlight() {

    return inFlight.get();
  }

  public Metrics metrics() {

    return new Metrics(
        capacity,
        inFlight.get(),
        accepted.sum(),
        rejected.sum(),
        completed.sum(),
        failed.sum());
  }

  public boolean isAccepting() {

    return accepting.get();
  }

  @Override
  public void close() {

    if (!accepting.getAndSet(false)) {

      return;
    }

    executor.shutdown();

    try {

      if (!executor.awaitTermination(
          shutdownTimeout.toMillis(),
          TimeUnit.MILLISECONDS)) {

        executor.shutdownNow();

        if (!executor.awaitTermination(
            shutdownTimeout.toMillis(),
            TimeUnit.MILLISECONDS)) {

          System.err.println(
              "Executor did not terminate");
        }
      }

    } catch (InterruptedException exception) {

      executor.shutdownNow();

      Thread.currentThread().interrupt();
    }
  }

  public record Metrics(
      int capacity,
      int inFlight,
      long accepted,
      long rejected,
      long completed,
      long failed) {
  }
}
