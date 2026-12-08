package com.mm.wusd.bridge.reconciliation;

import org.springframework.stereotype.Service;

import static com.mm.wusd.bridge.reconciliation.ReconciliationModels.*;

@Service
public class ReconciliationService {

  private final ReconciliationSnapshotRepository snapshots;
  private final ChainSupplyReader chain;
  private final ReconciliationEvaluator evaluator;
  private final ReconciliationReportRepository reports;

  public ReconciliationService(
    ReconciliationSnapshotRepository snapshots, ChainSupplyReader chain,
    ReconciliationEvaluator evaluator, ReconciliationReportRepository reports
  ) {

    this.snapshots = snapshots;
    this.chain = chain;
    this.evaluator = evaluator;
    this.reports = reports;
  }

  // Intentionally not @Transactional.
  public long run(Scope scope) {

    DbSnapshot database = snapshots.read(scope);

    if (database.scannerHalted()) {
      throw new IllegalStateException(
        "Burn scanner halted; investigate before reconciling");
    }

    long checkpoint = database.nextBlock() - 1;

    if (checkpoint < 0 || database.checkpointHash() == null) {

      throw new IllegalStateException(
        "No complete indexed checkpoint available");
    }

    ChainSnapshot blockchain = chain.read(
      scope, checkpoint,
      database.checkpointHash()
    );

    Report report = evaluator.evaluate(scope, database, blockchain);

    return reports.save(report);
  }
}
