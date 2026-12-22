package com.mm.wusd.bridge.concurrency;

import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;

import com.mm.wusd.telemetry.Trace;

import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;

public final class WorkloadExecutors implements AutoCloseable {

  private final Map<Workload, BoundedExecutor> executors;

  public WorkloadExecutors(WorkloadLimits limits) {
    Objects.requireNonNull(limits);

    EnumMap<Workload, BoundedExecutor> created = new EnumMap<>(Workload.class);

    for (Workload workload : Workload.values()) {
      created.put(workload, new BoundedExecutor("wusd-" + workload.name().toLowerCase(Locale.ROOT),
          limits.limitFor(workload), limits.shutdownTimeout()));
    }

    this.executors = Map.copyOf(created);
  }

  public <T> Optional<CompletableFuture<T>> trySubmit(Workload workload, Callable<T> task) {
    Objects.requireNonNull(task);

    Context captured = Context.current();

    return executor(workload).trySubmit(() -> {
      try (Trace trace = Trace.start("worker." + workload.name().toLowerCase(Locale.ROOT), SpanKind.INTERNAL,
          captured)) {
        try {
          return task.call();
        } catch (Exception | Error failure) {
          trace.failed();
          throw failure;
        }
      }
    });
  }

  public int availableCapacity(Workload workload) {
    return executor(workload).availableCapacity();
  }

  public BoundedExecutor.Metrics metrics(Workload workload) {
    return executor(workload).metrics();
  }

  public Map<Workload, BoundedExecutor.Metrics> allMetrics() {
    EnumMap<Workload, BoundedExecutor.Metrics> result = new EnumMap<>(Workload.class);

    for (Workload workload : Workload.values()) {
      result.put(workload, metrics(workload));
    }

    return Map.copyOf(result);
  }

  private BoundedExecutor executor(Workload workload) {
    return Objects.requireNonNull(executors.get(workload), "Unknown workload");
  }

  @Override
  public void close() {
    for (BoundedExecutor executor : executors.values()) {
      executor.close();
    }
  }
}
