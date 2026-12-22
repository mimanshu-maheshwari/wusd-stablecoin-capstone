package com.mm.wusd.bridge.cluster;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;

import com.mm.wusd.bridge.burn.BurnBlockIndexer;
import com.mm.wusd.bridge.burn.PayoutWorker;
import com.mm.wusd.bridge.concurrency.Workload;
import com.mm.wusd.bridge.concurrency.WorkloadExecutors;
import com.mm.wusd.bridge.outbox.MintOutboxRepository;
import com.mm.wusd.bridge.outbox.MintWorkClaim;
import com.mm.wusd.bridge.resilience.DurableWorkDispatcher;
import com.mm.wusd.bridge.settlement.CoreBankingNoticeWorker;
import com.mm.wusd.bridge.settlement.MintRecoveryOrchestrator;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.web3j.crypto.Credentials;

@Component
@EnableScheduling
@ConditionalOnProperty(prefix = "wusd.cluster-workers", name = "enabled", havingValue = "true")
public class ClusterWorkers {

  private static final Logger LOG = LoggerFactory.getLogger(ClusterWorkers.class);

  private final WorkloadExecutors executors;
  private final DurableWorkDispatcher dispatcher;
  private final MintOutboxRepository outbox;
  private final MintRecoveryOrchestrator mint;
  private final BurnBlockIndexer burn;
  private final PayoutWorker payout;
  private final CoreBankingNoticeWorker notice;
  private final JdbcTemplate jdbc;

  private final String privateKey;
  private final String contract;
  private final String workerId;
  private final long chainId;
  private final int safetyDepth;

  private final AtomicBoolean ready = new AtomicBoolean();
  private final AtomicBoolean burnInFlight = new AtomicBoolean();
  private final AtomicBoolean payoutInFlight = new AtomicBoolean();
  private final AtomicBoolean noticeInFlight = new AtomicBoolean();

  public ClusterWorkers(WorkloadExecutors executors, MintOutboxRepository outbox, MintRecoveryOrchestrator mint,
      BurnBlockIndexer burn,
      PayoutWorker payout, CoreBankingNoticeWorker notice, JdbcTemplate jdbc,
      @Value("${wusd.cluster-workers.private-key:}") String privateKey,
      @Value("${wusd.mint.signer-address:}") String signer,
      @Value("${wusd.mint.contract-address:}") String contract,
      @Value("${wusd.mint.chain-id:1337}") long chainId,
      @Value("${wusd.burn.safety-depth:3}") int safetyDepth,
      @Value("${wusd.outbox.worker.enabled:false}") boolean legacyMint,
      @Value("${wusd.burn.indexer.enabled:false}") boolean legacyBurn,
      @Value("${wusd.burn.payout.enabled:false}") boolean legacyPayout,
      @Value("${wusd.core-banking.notifier.enabled:false}") boolean legacyNotice,
      @Value("${wusd.core-banking.operation-token:}") String bankToken) {

    if (legacyMint || legacyBurn || legacyPayout || legacyNotice) {
      throw new IllegalStateException("Legacy schedulers must be disabled when cluster workers are enabled");
    }

    if (privateKey.isBlank() || bankToken.isBlank()
        || !Credentials.create(privateKey).getAddress().equalsIgnoreCase(signer)) {
      throw new IllegalStateException("Missing or invalid cluster signing/operation credentials");
    }

    if (!contract.matches("0x[0-9a-fA-F]{40}") || contract.equalsIgnoreCase("0x" + "0".repeat(40))) {
      throw new IllegalStateException("Invalid cluster contract address");
    }

    this.executors = executors;
    this.dispatcher = new DurableWorkDispatcher(executors);
    this.outbox = outbox;
    this.mint = mint;
    this.burn = burn;
    this.payout = payout;
    this.notice = notice;
    this.jdbc = jdbc;
    this.privateKey = privateKey;
    this.contract = contract;
    this.chainId = chainId;
    this.safetyDepth = safetyDepth;

    String hostname = System.getenv().getOrDefault("HOSTNAME", "local");
    this.workerId = hostname + "-" + UUID.randomUUID();
  }

  @EventListener(ApplicationReadyEvent.class)
  public void start() {
    ready.set(true);
    LOG.info("Cluster financial workers started: {}", workerId);
  }

  @EventListener(ContextClosedEvent.class)
  public void stop() {
    ready.set(false);
    LOG.info("Cluster financial worker admission stopped: {}", workerId);
  }

  @Scheduled(fixedDelayString = "${wusd.cluster-workers.mint-poll-ms:500}")
  public void pollMint() {
    if (ready.get()) {
      dispatcher.dispatch(Workload.MINT, 2, this::processOneMint);
    }
  }

  @Scheduled(fixedDelayString = "${wusd.cluster-workers.burn-poll-ms:1000}")
  public void pollBurn() {
    submitOne(Workload.BURN, burnInFlight, () -> burn.scanOne(chainId, contract, workerId, safetyDepth));
  }

  @Scheduled(fixedDelayString = "${wusd.cluster-workers.payout-poll-ms:1000}")
  public void pollPayout() {
    submitOne(Workload.PAYOUT, payoutInFlight, () -> payout.runOnce(1, Duration.ofSeconds(90)));
  }

  @Scheduled(fixedDelayString = "${wusd.cluster-workers.notice-poll-ms:1000}")
  public void pollNotice() {
    submitOne(Workload.PAYOUT, noticeInFlight, () -> notice.runOnce(1, Duration.ofSeconds(90)));
  }

  private String processOneMint() {
    if (!ready.get()) {
      return "STOPPING";
    }

    var claims = outbox.claimBatch(workerId, 1, Duration.ofSeconds(120));

    if (claims.isEmpty()) {
      return "NO_WORK";
    }

    MintWorkClaim claim = claims.getFirst();

    try {
      String result = mint.resume(claim, privateKey);

      if (!"MINT_FINALIZED".equals(result) && !"LEASE_LOST".equals(result)) {
        int delay = switch (result) {
          case "SUBMITTED", "AWAIT_RECEIPT" -> 3;
          case "UNCERTAIN" -> 15;
          default -> 60;
        };

        defer(claim, delay);
      }

      LOG.info("Mint worker={} deposit={} result={}", workerId, claim.depositId(), result);
      return result;
    } catch (RuntimeException exception) {
      defer(claim, 15);
      LOG.warn("Mint deferred: deposit={} failure={}", claim.depositId(), exception.getClass().getSimpleName());
      return "DEFERRED";
    }
  }

  private void defer(MintWorkClaim claim, int seconds) {
    jdbc.update("""
        UPDATE mint_outbox
        SET lease_expires_at = now() + (? * INTERVAL '1 second'), updated_at = now()
        WHERE id = ? AND status = 'CLAIMED' AND claimed_by = ? AND lease_token = ? AND lease_expires_at > now()
        """, seconds, claim.id(), claim.claimedBy(), claim.leaseToken());
  }

  private void submitOne(Workload workload, AtomicBoolean gate, Callable<?> task) {
    if (!ready.get() || !gate.compareAndSet(false, true)) {
      return;
    }

    try {
      var future = executors.trySubmit(workload, () -> {
        if (ready.get()) {
          return task.call();
        }

        return null;
      });

      if (future.isEmpty()) {
        gate.set(false);
        return;
      }

      future.get().whenComplete((result, failure) -> {
        gate.set(false);

        if (failure != null) {
          LOG.warn("Cluster workload {} deferred: {}", workload, failure.getClass().getSimpleName());
        }
      });
    } catch (RuntimeException exception) {
      gate.set(false);
      throw exception;
    }
  }
}
