package com.mm.wusd.bridge.resilience;

import java.time.Duration;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;

import org.springframework.transaction.support.TransactionSynchronizationManager;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.retry.Retry;

public final class DependencyExecutor {

  private final DependencyPolicies policies;

  public DependencyExecutor(
      DependencyPolicies policies) {

    this.policies = Objects.requireNonNull(
        policies);
  }

  public <T> T read(
      Dependency dependency,
      Duration budget,
      Function<OperationDeadline, T> operation) {

    requireReadDependency(dependency);

    requireNoTransaction();

    OperationDeadline deadline = OperationDeadline.after(budget);

    Supplier<T> attempt = () -> {

      deadline.requireRemaining();

      return executeAttempt(
          dependency,

          () -> operation.apply(deadline));
    };

    Supplier<T> retried = Retry.decorateSupplier(
        policies.policy(dependency)
            .retry(),
        attempt);

    return retried.get();
  }

  public <T> T executeOnce(
      Dependency dependency,
      Duration budget,
      Function<OperationDeadline, T> operation) {

    requireNoTransaction();

    OperationDeadline deadline = OperationDeadline.after(budget);

    deadline.requireRemaining();

    return executeAttempt(
        dependency,

        () -> operation.apply(deadline));
  }

  private <T> T executeAttempt(
      Dependency dependency,
      Supplier<T> operation) {

    requireNoTransaction();

    if (Thread.currentThread().isInterrupted()) {

      throw new DependencyFailure(
          FailureKind.INTERRUPTED,
          "Dependency call interrupted");
    }

    var policy = policies.policy(dependency);

    Supplier<T> protectedCall = CircuitBreaker.decorateSupplier(
        policy.breaker(),
        operation);

    Supplier<T> bulkheaded = Bulkhead.decorateSupplier(
        policy.bulkhead(),
        protectedCall);

    Supplier<T> rateLimited = RateLimiter.decorateSupplier(
        policy.rateLimiter(),
        bulkheaded);

    return rateLimited.get();
  }

  private void requireReadDependency(
      Dependency dependency) {

    if (dependency != Dependency.BESU_READ

        && dependency != Dependency.BANK_AUDIT_READ) {

      throw new IllegalArgumentException(
          "Automatic retries are not allowed for "
              + dependency);
    }
  }

  private void requireNoTransaction() {

    if (TransactionSynchronizationManager
        .isActualTransactionActive()) {

      throw new IllegalStateException(
          "External dependency execution "
              + "inside an active transaction");
    }
  }
}
