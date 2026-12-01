package com.mm.wusd.bridge.settlement;

import com.mm.wusd.bridge.outbox.MintOutboxRepository;
import com.mm.wusd.bridge.outbox.MintWorkClaim;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

@Service
public class MintRecoveryWorker {

  private final MintOutboxRepository outbox;
  private final MintRecoveryOrchestrator orchestrator;

  private final String workerId =
    "mint-recovery-" + UUID.randomUUID();

  public MintRecoveryWorker(
    MintOutboxRepository outbox,
    MintRecoveryOrchestrator orchestrator
  ) {

    this.outbox = outbox;
    this.orchestrator = orchestrator;
  }

  public int runOnce(String developmentPrivateKey) {

    List<MintWorkClaim> claims = outbox.claimBatch(
      workerId,
      5,
      Duration.ofSeconds(60)
    );

    int finalized = 0;

    for (MintWorkClaim claim : claims) {
      try {
        String result = orchestrator.resume(
          claim,
          developmentPrivateKey
        );

        if ("MINT_FINALIZED".equals(result)) {
          finalized++;
        }

      } catch (RuntimeException ex) {
        // Keep the work durable. The expired lease
        // allows a later worker to resume it.
        System.err.printf(
          "Mint recovery deferred for outbox=%d: %s%n",
          claim.id(),
          ex.getMessage()
        );
      }
    }

    return finalized;
  }
}

