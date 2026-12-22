package com.mm.wusd.bridge.burn;

import java.time.Duration;
import java.util.UUID;

import org.springframework.stereotype.Service;

@Service
public class PayoutWorker {

  private final PayoutRepository payouts;
  private final BurnRepository burns;
  private final BurnChainVerifier verifier;
  private final CoreBankingPayoutClient banking;
  private final String workerId = "payout-" + UUID.randomUUID();

  public PayoutWorker(PayoutRepository payouts, BurnRepository burns, BurnChainVerifier verifier,
      CoreBankingPayoutClient banking) {
    this.payouts = payouts;
    this.burns = burns;
    this.verifier = verifier;
    this.banking = banking;
  }

  public int runOnce() {
    return runOnce(5, Duration.ofSeconds(30));
  }

  public int runOnce(int batchSize, Duration lease) {
    var claims = payouts.claim(workerId, batchSize, lease);
    int confirmed = 0;

    for (var claim : claims) {
      try {
        if (!payouts.stillOwned(claim)) {
          continue;
        }

        BurnEvent burn = claim.burn();

        if (burns.halted(burn.chainId(), burn.contract())) {
          continue;
        }

        verifier.verify(burn);

        if (!payouts.stillOwned(claim) || burns.halted(burn.chainId(), burn.contract())) {
          continue;
        }

        String receipt = banking.pay(claim);

        if (payouts.markAcknowledged(claim, receipt)) {
          confirmed++;
        }
      } catch (RuntimeException exception) {
        payouts.retry(claim, exception.getMessage() == null ? "Payout outcome unknown" : exception.getMessage());
      }
    }

    return confirmed;
  }
}
