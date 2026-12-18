package com.mm.wusd.bridge.resilience;

import static org.junit.jupiter.api.Assertions.*;

import java.net.ConnectException;
import java.net.SocketTimeoutException;

import org.junit.jupiter.api.Test;

class FailureClassifierTest {

  @Test
  void connectionFailureIsRetryable() {
    var failure = new ConnectException("Connection refused");
    assertEquals(
        FailureKind.TRANSIENT_TRANSPORT,
        FailureClassifier.classify(failure));
    assertTrue(FailureClassifier.retryableRead(failure));
  }

  @Test
  void wrappedTimeoutIsDetected() {
    var failure = new IllegalStateException(
        new SocketTimeoutException());

    assertEquals(
        FailureKind.TRANSIENT_TRANSPORT,
        FailureClassifier.classify(failure));
  }

  @Test
  void authenticationIsNotRetryable() {
    var failure = new DependencyFailure(
        FailureKind.AUTHENTICATION,
        "Unauthorized");

    assertFalse(FailureClassifier.retryableRead(failure));
  }

  @Test
  void http503IsRetryable() {
    assertEquals(
        FailureKind.REMOTE_UNAVAILABLE,
        FailureClassifier.classifyStatus(503));
  }

  @Test
  void conflictIsNotTransientFailure() {
    assertEquals(
        FailureKind.INVALID_REQUEST,
        FailureClassifier.classifyStatus(409));
  }

  @Test
  void interruptionIsNotRetryable() {
    assertFalse(FailureClassifier.retryableRead(new InterruptedException()));
  }

  @Test
  void unknownProgrammingFailureIsNotRetried() {
    assertFalse(
        FailureClassifier.retryableRead(
            new NullPointerException()));
  }
}
