package com.mm.wusd.bridge.reconciliation;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import static com.mm.wusd.bridge.reconciliation.ReconciliationModels.*;

@Repository
public class ReconciliationReportRepository {

  private final JdbcTemplate jdbc;

  public ReconciliationReportRepository(
    JdbcTemplate jdbc
  ) {
    this.jdbc = jdbc;
  }

  @Transactional
  public long save(Report report) {

    DbSnapshot db = report.database();
    ChainSnapshot chain = report.chain();

    Long runId = jdbc.queryForObject(
      """
        INSERT INTO reconciliation_run (
            chain_id,
            contract_address,
            checkpoint_block,
            checkpoint_hash,
            db_minted_units,
            db_burned_units,
            db_acked_payout_units,
            db_pending_payout_units,
            db_quarantined_burn_units,
            chain_supply_units,
            status,
            summary,
            completed_at
        )
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now())
        RETURNING id
        """, Long.class, report.scope().chainId(),
      report.scope().contract().toLowerCase(java.util.Locale.ROOT),
      chain.blockNumber(), chain.blockHash().toLowerCase(java.util.Locale.ROOT),
      db.verifiedMintUnits(), db.indexedBurnUnits(),
      db.acknowledgedPayoutUnits(), db.outstandingPayoutUnits(),
      db.quarantinedBurnUnits(), chain.totalSupplyUnits(),
      report.status().name(), "Findings: " + report.findings().size()
    );

    for (Finding finding : report.findings()) {
      jdbc.update(
        """
          INSERT INTO reconciliation_finding (
              run_id,
              code,
              severity,
              expected_value,
              actual_value,
              description
          )
          VALUES (?, ?, ?, ?, ?, ?)
          """, runId, finding.code(), finding.severity().name(),
        finding.expected(), finding.actual(), finding.description()
      );
    }

    return runId;
  }
}

