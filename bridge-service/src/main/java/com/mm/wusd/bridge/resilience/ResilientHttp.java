package com.mm.wusd.bridge.resilience;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import java.util.function.Function;

import com.mm.wusd.telemetry.Trace;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;

public final class ResilientHttp {

  private final DependencyExecutor executor;
  private final HttpClient client;
  private final Duration requestTimeout;
  private final MeterRegistry meters;

  public ResilientHttp(DependencyExecutor executor, Duration connectTimeout, Duration requestTimeout) {
    this(executor, connectTimeout, requestTimeout, null);
  }

  public ResilientHttp(DependencyExecutor executor, Duration connectTimeout, Duration requestTimeout,
      MeterRegistry meters) {
    this.executor = executor;
    this.requestTimeout = requestTimeout;
    this.meters = meters;
    this.client = HttpClient.newBuilder().connectTimeout(connectTimeout).build();
  }

  public <T> T execute(Dependency dependency, boolean retryableRead, Function<Duration, T> operation) {
    if (executor == null) {
      return measuredAttempt(dependency, () -> operation.apply(requestTimeout));
    }

    if (retryableRead) {
      return executor.read(dependency, requestTimeout.multipliedBy(2).plusSeconds(1),
          deadline -> measuredAttempt(dependency, () -> operation.apply(deadline.limit(requestTimeout))));
    }

    return executor.executeOnce(dependency, requestTimeout,
        deadline -> measuredAttempt(dependency, () -> operation.apply(deadline.limit(requestTimeout))));
  }

  private <T> T measuredAttempt(Dependency dependency, java.util.function.Supplier<T> operation) {
    String name = dependency.name().toLowerCase(Locale.ROOT);
    String result = "success";
    long started = System.nanoTime();

    try (Trace trace = Trace.start("dependency." + name, SpanKind.CLIENT, Context.current())) {
      try {
        return operation.get();
      } catch (RuntimeException | Error failure) {
        result = "failure";
        trace.failed();
        throw failure;
      } finally {
        if (meters != null) {
          Timer.builder("wusd.dependency.attempt")
              .tag("dependency", name).tag("result", result)
              .publishPercentileHistogram()
              .serviceLevelObjectives(Duration.ofMillis(50), Duration.ofMillis(100), Duration.ofMillis(250),
                  Duration.ofMillis(500),
                  Duration.ofSeconds(1), Duration.ofSeconds(4), Duration.ofSeconds(5), Duration.ofSeconds(7))
              .register(meters).record(Duration.ofNanos(System.nanoTime() - started));
        }
      }
    }
  }

  public HttpResponse<String> send(HttpRequest request) {
    try {
      HttpRequest.Builder forwarded = HttpRequest.newBuilder(request,
          (name, value) -> !name.equalsIgnoreCase("traceparent") && !name.equalsIgnoreCase("tracestate")
              && !name.equalsIgnoreCase("baggage"));

      Trace.inject(forwarded);

      return client.send(forwarded.build(), HttpResponse.BodyHandlers.ofString());
    } catch (IOException failure) {
      throw new IllegalStateException("HTTP transport outcome uncertain", failure);
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("HTTP operation interrupted", failure);
    }
  }

  public static IllegalStateException unexpectedStatus(int status) {
    return new IllegalStateException("Unexpected HTTP status " + status,
        new DependencyFailure(FailureClassifier.classifyStatus(status), "Remote HTTP failure"));
  }
}
