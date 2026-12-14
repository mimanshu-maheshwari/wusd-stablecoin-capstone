package com.mm.wusd.bridge.audit;

import java.math.BigDecimal;
import java.sql.Timestamp;
// import java.time.ZoneOffset;
import java.util.UUID;

import com.mm.wusd.bridge.audit.AuditModel.Finding;
import com.mm.wusd.bridge.audit.AuditModel.Report;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
@ConditionalOnProperty(prefix = "wusd.audit", name = "enabled", havingValue = "true")
public class AuditStore {

  private final JdbcTemplate jdbc;
  private final TransactionTemplate transactions;

  public AuditStore(
      JdbcTemplate jdbc,
      PlatformTransactionManager transactionManager) {

    this.jdbc = jdbc;
    this.transactions = new TransactionTemplate(
        transactionManager);
  }

  public UUID record(Report report) {

    return transactions.execute(status -> {

      jdbc.update("""
          INSERT INTO wusd_audit_run (
              run_id,
              cutoff_at,
              chain_id,
              contract_address,
              bank_snapshot_id,
              chain_through_block,
              chain_through_hash,
              state,
              pending_count,
              bank_mint_units,
              chain_mint_units,
              bank_burn_units,
              chain_burn_units,
              finding_count
          )
          VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)
          """,
          report.runId(),
          Timestamp.from(report.cutoff()),
          // report.cutoff().atOffset(ZoneOffset.UTC),
          report.chainId(),
          report.contract(),
          report.bankSnapshotId(),
          report.chainThroughBlock(),
          report.chainThroughHash(),
          report.state().name(),
          report.pendingCount(),
          new BigDecimal(report.bankMintUnits()),
          new BigDecimal(report.chainMintUnits()),
          new BigDecimal(report.bankBurnUnits()),
          new BigDecimal(report.chainBurnUnits()),
          report.findings().size());

      int ordinal = 0;

      for (Finding finding : report.findings()) {

        jdbc.update("""
            INSERT INTO wusd_audit_finding (
                run_id,
                ordinal,
                flow,
                event_key,
                code,
                explanation
            )
            VALUES (?,?,?,?,?,?)
            """,
            report.runId(),
            ordinal++,
            finding.flow().name(),
            finding.eventKey(),
            finding.code(),
            finding.explanation());

        jdbc.update("""
            INSERT INTO wusd_audit_case (
                case_id,
                chain_id,
                contract_address,
                flow,
                event_key,
                code,
                first_run,
                last_run
            )
            VALUES (?,?,?,?,?,?,?,?)
            ON CONFLICT (
                chain_id,
                contract_address,
                flow,
                event_key,
                code
            )
            DO UPDATE SET
                last_run = EXCLUDED.last_run,
                last_seen_at = now(),
                seen_count =
                    wusd_audit_case.seen_count + 1,
                status = 'OPEN'
            """,
            UUID.randomUUID(),
            report.chainId(),
            report.contract(),
            finding.flow().name(),
            finding.eventKey(),
            finding.code(),
            report.runId(),
            report.runId());
      }

      return report.runId();
    });
  }
}
