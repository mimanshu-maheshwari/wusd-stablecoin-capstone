package com.mm.wusd.bridge.resilience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.ratelimiter.RequestNotPermitted;

class DependencyExecutorTest {

  @Test
  void transientReadFailureCanRecover() {

    var executor = executor();

    AtomicInteger calls = new AtomicInteger();

    String result = executor.read(

        Dependency.BESU_READ,

        Duration.ofSeconds(5),

        deadline -> {

          if (calls.incrementAndGet() == 1) {

            throw unavailable();
          }

          return "RECOVERED";
        });

    assertEquals(
        "RECOVERED",
        result);

    assertEquals(
        2,
        calls.get());
  }

  @Test
  void authenticationFailureIsNotRetried() {

    var executor = executor();

    AtomicInteger calls = new AtomicInteger();

    assertThrows(

        DependencyFailure.class,

        () -> executor.read(

            Dependency.BANK_AUDIT_READ,

            Duration.ofSeconds(5),

            deadline -> {

              calls.incrementAndGet();

              throw new DependencyFailure(
                  FailureKind.AUTHENTICATION,
                  "Invalid token");
            }));

    assertEquals(
        1,
        calls.get());
  }

  @Test
  void broadcastExecutesOnlyOnce() {

    var executor = executor();

    AtomicInteger calls = new AtomicInteger();

    assertThrows(

        DependencyFailure.class,

        () -> executor.executeOnce(

            Dependency.BESU_BROADCAST,

            Duration.ofSeconds(5),

            deadline -> {

              calls.incrementAndGet();

              throw unavailable();
            }));

    assertEquals(
        1,
        calls.get());
  }

  @Test
  void writeCannotUseAutomaticReadRetry() {

    var executor = executor();

    assertThrows(

        IllegalArgumentException.class,

        () -> executor.read(

            Dependency.BANK_PAYOUT,

            Duration.ofSeconds(5),

            deadline -> "unexpected"));
  }

  @Test
  void repeatedFailuresOpenCircuit() {

    var policies = policies();

    var executor = new DependencyExecutor(policies);

    AtomicInteger calls = new AtomicInteger();

    for (int i = 0; i < 2; i++) {

      assertThrows(

          DependencyFailure.class,

          () -> executor.executeOnce(

              Dependency.BESU_READ,

              Duration.ofSeconds(5),

              deadline -> {

                calls.incrementAndGet();

                throw unavailable();
              }));
    }

    CircuitBreaker breaker = policies.policy(
        Dependency.BESU_READ).breaker();

    assertEquals(
        CircuitBreaker.State.OPEN,
        breaker.getState());

    assertThrows(

        CallNotPermittedException.class,

        () -> executor.executeOnce(

            Dependency.BESU_READ,

            Duration.ofSeconds(5),

            deadline -> {

              calls.incrementAndGet();

              return "unexpected";
            }));

    assertEquals(
        2,
        calls.get());
  }

  @Test
  void halfOpenCanRecover() {

    var policies = policies();

    var executor = new DependencyExecutor(policies);

    CircuitBreaker breaker = policies.policy(
        Dependency.BESU_READ).breaker();

    breaker.transitionToOpenState();

    // Deterministic state-machine experiment.
    // Does not depend on sleeping for the open duration.

    breaker.transitionToHalfOpenState();

    String result = executor.executeOnce(

        Dependency.BESU_READ,

        Duration.ofSeconds(5),

        deadline -> "HEALTHY");

    assertEquals(
        "HEALTHY",
        result);

    assertEquals(
        CircuitBreaker.State.CLOSED,
        breaker.getState());
  }

  @Test
  void halfOpenFailureReopensCircuit() {

    var policies = policies();

    var executor = new DependencyExecutor(policies);

    CircuitBreaker breaker = policies.policy(
        Dependency.BESU_READ).breaker();

    breaker.transitionToOpenState();

    breaker.transitionToHalfOpenState();

    assertThrows(

        DependencyFailure.class,

        () -> executor.executeOnce(

            Dependency.BESU_READ,

            Duration.ofSeconds(5),

            deadline -> {

              throw unavailable();
            }));

    assertEquals(
        CircuitBreaker.State.OPEN,
        breaker.getState());
  }

  @Test
  void besuFailureDoesNotOpenBankCircuit() {

    var policies = policies();

    var executor = new DependencyExecutor(policies);

    policies.policy(
        Dependency.BESU_READ).breaker()
        .transitionToOpenState();

    String result = executor.executeOnce(

        Dependency.BANK_PAYOUT,

        Duration.ofSeconds(5),

        deadline -> "BANK_AVAILABLE");

    assertEquals(
        "BANK_AVAILABLE",
        result);
  }

  @Test
  void bulkheadRejectsExcessCalls()
      throws Exception {

    var executor = executor();

    CountDownLatch started = new CountDownLatch(1);

    CountDownLatch release = new CountDownLatch(1);

    try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {

      var running = workers.submit(() -> {

        return executor.executeOnce(

            Dependency.BESU_READ,

            Duration.ofSeconds(10),

            deadline -> {

              started.countDown();

              try {

                release.await(
                    10,
                    TimeUnit.SECONDS);

              } catch (InterruptedException ex) {

                Thread.currentThread()
                    .interrupt();

                throw new IllegalStateException(
                    ex);
              }

              return "DONE";
            });
      });

      try {

        assertTrue(
            started.await(
                5,
                TimeUnit.SECONDS));

        assertThrows(

            BulkheadFullException.class,

            () -> executor.executeOnce(

                Dependency.BESU_READ,

                Duration.ofSeconds(5),

                deadline -> "EXCESS"));

      } finally {

        release.countDown();
      }

      assertEquals(
          "DONE",

          running.get(
              5,
              TimeUnit.SECONDS));
    }
  }

  @Test
  void activeTransactionRejectsExternalCall() {

    var executor = executor();

    TransactionSynchronizationManager
        .setActualTransactionActive(true);

    try {

      assertThrows(

          IllegalStateException.class,

          () -> executor.executeOnce(

              Dependency.BESU_READ,

              Duration.ofSeconds(5),

              deadline -> "unexpected"));

    } finally {

      TransactionSynchronizationManager
          .setActualTransactionActive(false);
    }
  }

  @Test
  void rateLimiterRejectsExhaustedBudget() {

    var policies = policies();

    var executor = new DependencyExecutor(policies);

    // Remove the available permits for this
    // deterministic admission experiment.

    policies.policy(
        Dependency.BANK_PAYOUT).rateLimiter()
        .drainPermissions();

    assertThrows(

        RequestNotPermitted.class,

        () -> executor.executeOnce(

            Dependency.BANK_PAYOUT,

            Duration.ofSeconds(5),

            deadline -> "unexpected"));
  }

  private DependencyExecutor executor() {

    return new DependencyExecutor(
        policies());
  }

  private DependencyPolicies policies() {

    return new DependencyPolicies(

        new ResilienceSettings(
            4,
            2,
            50,
            100,
            Duration.ofSeconds(30),
            Duration.ofSeconds(30),
            1,
            2,
            Duration.ofMillis(10),
            1,
            1000));
  }

  private DependencyFailure unavailable() {

    return new DependencyFailure(

        FailureKind.REMOTE_UNAVAILABLE,

        "Injected dependency outage");
  }
}
