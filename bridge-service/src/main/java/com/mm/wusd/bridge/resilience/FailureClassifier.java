package com.mm.wusd.bridge.resilience;

import java.io.EOFException;
import java.net.ConnectException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;

import javax.net.ssl.SSLException;

import org.springframework.web.client.RestClientResponseException;

import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.ratelimiter.RequestNotPermitted;

public final class FailureClassifier {

  private FailureClassifier() {
  }

  public static FailureKind classify(Throwable failure) {
    Throwable current = failure;
    while (current != null) {
      if (current instanceof DependencyFailure classified) {
        return classified.kind();
      }

      if (current instanceof CallNotPermittedException) {
        return FailureKind.CIRCUIT_OPEN;
      }

      if (current instanceof BulkheadFullException || current instanceof RequestNotPermitted) {
        return FailureKind.LOCAL_CAPACITY_EXHAUSTED;
      }

      if (current instanceof InterruptedException || current instanceof CancellationException) {
        return FailureKind.INTERRUPTED;
      }

      if (current instanceof SSLException || current instanceof UnknownHostException) {
        return FailureKind.PROTOCOL_ERROR;
      }

      if (current instanceof HttpTimeoutException
          || current instanceof SocketTimeoutException
          || current instanceof TimeoutException
          || current instanceof ConnectException
          || current instanceof SocketException
          || current instanceof EOFException) {
        return FailureKind.TRANSIENT_TRANSPORT;
      }

      if (current instanceof RestClientResponseException response) {
        return classifyStatus(response.getStatusCode().value());
      }

      if (current == current.getCause()) {
        break;
      }

      current = current.getCause();
    }

    return FailureKind.UNKNOWN;
  }

  public static FailureKind classifyStatus(int status) {

    return switch (status) {

      case 401, 403 -> FailureKind.AUTHENTICATION;
      case 408 -> FailureKind.TRANSIENT_TRANSPORT;
      case 429 -> FailureKind.REMOTE_OVERLOADED;
      case 500, 502, 503, 504 -> FailureKind.REMOTE_UNAVAILABLE;
      default -> {
        if (status >= 400 && status < 500) {
          yield FailureKind.INVALID_REQUEST;
        }
        if (status >= 500) {
          yield FailureKind.PROTOCOL_ERROR;
        }
        yield FailureKind.UNKNOWN;
      }
    };
  }

  public static boolean retryableRead(Throwable failure) {

    return switch (classify(failure)) {
      case TRANSIENT_TRANSPORT,
          REMOTE_OVERLOADED,
          REMOTE_UNAVAILABLE ->
        true;
      default -> false;
    };
  }

  public static boolean recordBreakerFailure(Throwable failure) {

    return switch (classify(failure)) {
      case TRANSIENT_TRANSPORT,
          REMOTE_OVERLOADED,
          REMOTE_UNAVAILABLE,
          PROTOCOL_ERROR ->
        true;
      default -> false;
    };
  }

  public static boolean ignoreBreakerFailure(Throwable failure) {
    return !recordBreakerFailure(failure);
  }
}
