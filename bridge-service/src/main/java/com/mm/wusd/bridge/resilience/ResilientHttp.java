package com.mm.wusd.bridge.resilience;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.function.Function;

public final class ResilientHttp {

  private final DependencyExecutor executor;
  private final HttpClient client;
  private final Duration requestTimeout;

  public ResilientHttp(DependencyExecutor executor, Duration connectTimeout, Duration requestTimeout) {
    this.executor = executor;
    this.requestTimeout = requestTimeout;
    this.client = HttpClient.newBuilder().connectTimeout(connectTimeout).build();
  }

  public <T> T execute(Dependency dependency, boolean retryableRead, Function<Duration, T> operation) {
    if (executor == null) {
      return operation.apply(requestTimeout);
    }

    if (retryableRead) {
      return executor.read(dependency, requestTimeout.multipliedBy(2).plusSeconds(1),
          deadline -> operation.apply(deadline.limit(requestTimeout)));
    }

    return executor.executeOnce(dependency, requestTimeout,
        deadline -> operation.apply(deadline.limit(requestTimeout)));
  }

  public HttpResponse<String> send(HttpRequest request) {
    try {
      return client.send(request, HttpResponse.BodyHandlers.ofString());
    } catch (IOException exception) {
      throw new IllegalStateException("HTTP transport outcome uncertain", exception);
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("HTTP operation interrupted", exception);
    }
  }

  public static IllegalStateException unexpectedStatus(int status) {
    return new IllegalStateException("Unexpected HTTP status " + status,
        new DependencyFailure(FailureClassifier.classifyStatus(status), "Remote HTTP failure"));
  }
}
