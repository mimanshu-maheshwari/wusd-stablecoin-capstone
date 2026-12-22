package com.mm.wusd.bridge.audit;

import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.mm.wusd.bridge.audit.AuditModel.BankSnapshot;
import com.mm.wusd.bridge.audit.AuditModel.ChainSnapshot;
import com.mm.wusd.bridge.audit.AuditModel.Finding;
import com.mm.wusd.bridge.audit.AuditModel.Flow;
import com.mm.wusd.bridge.audit.AuditModel.Report;
import com.mm.wusd.bridge.audit.AuditModel.State;

import com.mm.wusd.telemetry.Trace;
import io.opentelemetry.api.trace.SpanKind;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(prefix = "wusd.audit", name = "enabled", havingValue = "true")
public final class AuditJob {

  private final CoreBankingLedgerEvidence bankSource;
  private final CanonicalChainEvidence chainSource;
  private final TransactionAuditor auditor;
  private final AuditStore store;

  private final long chainId;
  private final String contract;
  private final Duration mintSla;
  private final Duration burnSla;

  public AuditJob(CoreBankingLedgerEvidence bankSource, CanonicalChainEvidence chainSource, TransactionAuditor auditor,
      AuditStore store,
      @Value("${wusd.audit.chain-id}") long chainId,
      @Value("${wusd.audit.contract}") String contract,
      @Value("${wusd.audit.mint-sla-seconds:1800}") long mintSla,
      @Value("${wusd.audit.burn-sla-seconds:3600}") long burnSla) {

    if (chainId <= 0 || mintSla < 0 || burnSla < 0) {
      throw new IllegalArgumentException("Invalid audit configuration");
    }

    this.bankSource = bankSource;
    this.chainSource = chainSource;
    this.auditor = auditor;
    this.store = store;
    this.chainId = chainId;
    this.contract = AuditModel.hex(contract, 40, "contract");
    this.mintSla = Duration.ofSeconds(mintSla);
    this.burnSla = Duration.ofSeconds(burnSla);
  }

  public Report runAt(Instant cutoff) {
    try (Trace trace = Trace.root("audit.independent.run", SpanKind.INTERNAL)) {
      try {
        Report report = execute(cutoff);

        trace.outcome(report.state());

        if (report.state() == State.BLOCKED || report.state() == State.EXCEPTIONS) {
          trace.failed();
        }

        return report;
      } catch (RuntimeException | Error failure) {
        trace.failed();
        throw failure;
      }
    }
  }

  private Report execute(Instant cutoff) {
    UUID runId = UUID.randomUUID();
    BankSnapshot bank;

    try {
      bank = Trace.call("audit.bank.snapshot", () -> bankSource.fetchSnapshot(cutoff));
    } catch (RuntimeException failure) {
      return blocked(runId, cutoff, null, null, "BANK_SOURCE_UNAVAILABLE", failure);
    }

    ChainSnapshot chain;

    try {
      chain = Trace.call("audit.chain.snapshot", () -> chainSource.fetchSnapshot(cutoff));
    } catch (RuntimeException failure) {
      return blocked(runId, cutoff, bank, null, "CHAIN_SOURCE_UNAVAILABLE", failure);
    }

    Report report;

    try {
      report = Trace.call("audit.evaluate",
          () -> auditor.evaluate(runId, cutoff, chainId, contract, bank, chain, mintSla, burnSla));
    } catch (RuntimeException failure) {
      return blocked(runId, cutoff, bank, chain, "EVIDENCE_INCOMPLETE", failure);
    }

    store.record(report);

    return report;
  }

  private Report blocked(UUID runId, Instant cutoff, BankSnapshot bank, ChainSnapshot chain, String code,
      RuntimeException failure) {
    Finding finding = new Finding(code, Flow.SYSTEM, "__SOURCE__",
        "Evidence unavailable or invalid: " + failure.getClass().getSimpleName());

    Report report = new Report(runId, cutoff, chainId, contract, bank == null ? null : bank.snapshotId(),
        chain == null ? null : chain.throughBlock(), chain == null ? null : chain.throughHash(), State.BLOCKED,
        0, BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO, List.of(finding));

    store.record(report);

    return report;
  }
}
