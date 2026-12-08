package com.mm.wusd.bridge.reconciliation;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import static com.mm.wusd.bridge.reconciliation.ReconciliationModels.Scope;

@Component
@ConditionalOnProperty(
  name = "wusd.reconciliation.run-once",
  havingValue = "true"
)
public class ReconciliationCommand implements ApplicationRunner {

  private final ReconciliationService reconciliation;

  public ReconciliationCommand(
    ReconciliationService reconciliation
  ) {
    this.reconciliation = reconciliation;
  }

  @Override
  public void run(ApplicationArguments args) {

    String chainValue = System.getenv("WUSD_RECONCILIATION_CHAIN_ID");

    String contract = System.getenv("WUSD_RECONCILIATION_CONTRACT");

    if (chainValue == null || contract == null || contract.isBlank()) {
      throw new IllegalStateException(
        "Reconciliation chain and contract not configured");
    }

    long chainId = Long.parseLong(chainValue);

    long runId = reconciliation.run(new Scope(chainId, contract));

    System.out.println("wUSD reconciliation run saved: " + runId);
  }
}

