package com.mm.wusd.bridge.concurrency;

import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;

public final class WorkloadExecutors
    implements AutoCloseable {

  private final Map<Workload, BoundedExecutor> executors;

  public WorkloadExecutors(
      WorkloadLimits limits) {

    Objects.requireNonNull(limits);

    EnumMap<Workload, BoundedExecutor> created = new EnumMap<>(Workload.class);

    for (Workload workload : Workload.values()) {

      created.put(
          workload,
          new BoundedExecutor("wusd-" + workload.name().toLowerCase(java.util.Locale.ROOT),

              limits.limitFor(workload),

              limits.shutdownTimeout()));
    }

    this.executors = Map.copyOf(created);
  }

  public <T> Optional<CompletableFuture<T>> trySubmit(
      Workload workload,
      Callable<T> task) {

    return executor(workload).trySubmit(task);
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
