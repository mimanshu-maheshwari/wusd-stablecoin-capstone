package com.mm.wusd.bridge.concurrency;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

import java.util.concurrent.CompletableFuture;

import com.mm.wusd.bridge.audit.AuditJob;
import com.mm.wusd.bridge.audit.AuditModel.Report;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(prefix = "wusd.concurrency", name = "enabled", havingValue = "true")
@ConditionalOnBean(AuditJob.class)
public class AuditExecutionService {

  private final AuditJob auditJob;

  private final WorkloadExecutors executors;

  public AuditExecutionService(
      AuditJob auditJob,
      WorkloadExecutors executors) {

    this.auditJob = auditJob;

    this.executors = executors;
  }

  public Optional<CompletableFuture<Report>> tryRunAt(
      Instant cutoff) {

    Objects.requireNonNull(cutoff);

    return executors.trySubmit(
        Workload.AUDIT,

        () -> auditJob.runAt(cutoff));
  }
}
