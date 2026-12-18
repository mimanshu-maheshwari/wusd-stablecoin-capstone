package com.mm.wusd.bridge.resilience;

import java.util.Objects;

public class DependencyFailure extends RuntimeException {

  private final FailureKind kind;

  public DependencyFailure(FailureKind kind, String message, Throwable cause) {
    super(message, cause);
    this.kind = Objects.requireNonNull(kind);
  }

  public DependencyFailure(FailureKind kind, String message) {
    this(kind, message, null);
  }

  public FailureKind kind() {
    return kind;
  }
}
