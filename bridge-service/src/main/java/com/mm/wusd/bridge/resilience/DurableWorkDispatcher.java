package com.mm.wusd.bridge.resilience;

import java.util.Objects;
import java.util.concurrent.Callable;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.mm.wusd.bridge.concurrency.Workload;
import com.mm.wusd.bridge.concurrency.WorkloadExecutors;

public final class DurableWorkDispatcher {

  private static final Logger LOG = LoggerFactory.getLogger(DurableWorkDispatcher.class);
  private final WorkloadExecutors executors;

  public DurableWorkDispatcher(WorkloadExecutors executors) {
    this.executors = Objects.requireNonNull(executors);
  }

  public int dispatch(
      Workload workload,
      int maximumAdmissions,
      Callable<?> claimAndProcessOne) {

    Objects.requireNonNull(workload);

    Objects.requireNonNull(claimAndProcessOne);

    if (maximumAdmissions < 1) {
      throw new IllegalArgumentException("Maximum admissions must be positive");
    }

    int admissionBudget = Math.min(
        maximumAdmissions,
        executors.availableCapacity(workload));

    int accepted = 0;
    for (int i = 0; i < admissionBudget; i++) {
      var future = executors.trySubmit(
          workload,
          () -> {
            claimAndProcessOne.call();
            return null;
          });

      if (future.isEmpty()) {
        break;
      }

      future.get().whenComplete(
          (result, failure) -> {
            if (failure != null) {
              LOG.error("Workload {} failed", workload, failure);
            }
          });
      accepted++;
    }
    return accepted;
  }
}
