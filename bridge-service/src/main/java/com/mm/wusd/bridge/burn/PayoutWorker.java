package com.mm.wusd.bridge.burn;

import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

@Service
public class PayoutWorker {

  private final PayoutRepository payouts;
  private final BurnRepository burns;
  private final BurnChainVerifier verifier;
  private final CoreBankingPayoutClient banking;

  private final String workerId = "payout-" + UUID.randomUUID();

  public PayoutWorker(
    PayoutRepository payouts, BurnRepository burns, BurnChainVerifier verifier,
    CoreBankingPayoutClient banking
  ) {

    this.payouts = payouts;
    this.burns = burns;
    this.verifier = verifier;
    this.banking = banking;
  }

  public int runOnce() {
    List<PayoutRepository.PayoutClaim> claims =
      payouts.claim(workerId, 5, Duration.ofSeconds(30));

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

        // RPC calls occur outside any
        // PostgreSQL transaction.
        verifier.verify(burn);

        if (!payouts.stillOwned(claim)) {
          continue;
        }

        if (burns.halted(burn.chainId(), burn.contract())) {
          continue;
        }

        // Only the bank can guarantee
        // receiver-side payout idempotency.
        String receipt = banking.pay(claim);

        if (payouts.markAcknowledged(claim, receipt)) {
          confirmed++;
        }

      } catch (RuntimeException ex) {

        // A timeout does not mean the
        // bank failed to execute payment.
        // Retry uses the same payout ID.
        payouts.retry(
          claim,
          ex.getMessage() == null ? "Payout outcome unknown" : ex.getMessage()
        );
      }
    }

    return confirmed;
  }
}
