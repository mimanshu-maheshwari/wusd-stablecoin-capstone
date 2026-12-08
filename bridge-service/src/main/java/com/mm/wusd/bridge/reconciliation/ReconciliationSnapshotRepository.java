package com.mm.wusd.bridge.reconciliation;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Locale;

import static com.mm.wusd.bridge.reconciliation.ReconciliationModels.DbSnapshot;
import static com.mm.wusd.bridge.reconciliation.ReconciliationModels.Scope;

@Repository
public class ReconciliationSnapshotRepository {

  private final JdbcTemplate jdbc;

  public ReconciliationSnapshotRepository(
    JdbcTemplate jdbc
  ) {
    this.jdbc = jdbc;
  }

  @Transactional(
    readOnly = true,
    isolation = Isolation.REPEATABLE_READ
  )
  public DbSnapshot read(Scope scope) {
    String contract = scope.contract().toLowerCase(Locale.ROOT);
    var cursor = jdbc.query(
      """
        SELECT
            next_block,
            halted_reason IS NOT NULL AS halted
        FROM burn_scan_cursor
        WHERE chain_id = ?
          AND contract_address = ?
        """,
      (rs, row) -> new Cursor(
        rs.getLong("next_block"),
        rs.getBoolean("halted")
      ),
      scope.chainId(),
      contract
    ).stream().findFirst().orElseThrow(
      () -> new IllegalStateException(
        "Burn scanner cursor not initialized"
      )
    );

    long checkpoint = cursor.nextBlock() - 1;

    String checkpointHash = jdbc.query(
      """
        SELECT block_hash
        FROM burn_indexed_block
        WHERE chain_id = ?
          AND contract_address = ?
          AND block_number = ?
        """,
      (rs, row) -> rs.getString(1),
      scope.chainId(),
      contract,
      checkpoint
    ).stream().findFirst().orElse(null);

    BigInteger minted = amount(
      """
        SELECT COALESCE(SUM(amount_units), 0)
        FROM mint_verification
        WHERE chain_id = ?
          AND contract_address = ?
          AND block_number <= ?
        """,
      scope.chainId(), contract, checkpoint
    );

    BigInteger burned = amount(
      """
        SELECT COALESCE(SUM(amount_units), 0)
        FROM burn_event_inbox
        WHERE chain_id = ?
          AND contract_address = ?
          AND block_number <= ?
        """,
      scope.chainId(), contract, checkpoint
    );

    BigInteger acknowledged = amount(
      """
        SELECT COALESCE(SUM(p.amount_units), 0)
        FROM fiat_payout_obligation p
        JOIN burn_event_inbox b
          ON b.id = p.burn_event_id
        WHERE b.chain_id = ?
          AND b.contract_address = ?
          AND b.block_number <= ?
          AND p.status = 'ACKED'
        """,
      scope.chainId(), contract, checkpoint
    );

    BigInteger outstanding = amount(
      """
        SELECT COALESCE(SUM(p.amount_units), 0)
        FROM fiat_payout_obligation p
        JOIN burn_event_inbox b
          ON b.id = p.burn_event_id
        WHERE b.chain_id = ?
          AND b.contract_address = ?
          AND b.block_number <= ?
          AND p.status IN ('READY', 'CLAIMED')
        """,
      scope.chainId(), contract, checkpoint
    );

    BigInteger quarantined = amount(
      """
        SELECT COALESCE(SUM(amount_units), 0)
        FROM burn_event_inbox
        WHERE chain_id = ?
          AND contract_address = ?
          AND block_number <= ?
          AND status = 'QUARANTINED'
        """,
      scope.chainId(), contract, checkpoint
    );

    long unverifiedIntents = count(
      """
        SELECT COUNT(*)
        FROM mint_intent i
        LEFT JOIN mint_verification v
          ON v.outbox_id = i.outbox_id
        WHERE i.chain_id = ?
          AND i.contract_address = ?
          AND v.id IS NULL
        """,
      scope.chainId(), contract
    );

    long missingNotices = count(
      """
        SELECT COUNT(*)
        FROM mint_verification v
        JOIN mint_intent i
          ON i.outbox_id = v.outbox_id
        LEFT JOIN core_banking_settlement_notice n
          ON n.mint_outbox_id = v.outbox_id
        WHERE v.chain_id = ?
          AND v.contract_address = ?
          AND v.block_number <= ?
          AND n.id IS NULL
        """,
      scope.chainId(), contract, checkpoint
    );

    long missingObligations = count(
      """
        SELECT COUNT(*)
        FROM burn_event_inbox b
        LEFT JOIN fiat_payout_obligation p
          ON p.burn_event_id = b.id
        WHERE b.chain_id = ?
          AND b.contract_address = ?
          AND b.block_number <= ?
          AND b.status = 'ELIGIBLE'
          AND p.id IS NULL
        """,
      scope.chainId(), contract, checkpoint
    );

    long acknowledgedWithoutReceipt = count(
      """
        SELECT COUNT(*)
        FROM fiat_payout_obligation p
        JOIN burn_event_inbox b
          ON b.id = p.burn_event_id
        WHERE b.chain_id = ?
          AND b.contract_address = ?
          AND b.block_number <= ?
          AND p.status = 'ACKED'
          AND (
              p.bank_receipt_id IS NULL
              OR p.bank_receipt_id = ''
          )
        """,
      scope.chainId(), contract, checkpoint
    );

    return new DbSnapshot(
      cursor.nextBlock(),
      checkpointHash,
      cursor.halted(),
      minted,
      burned,
      acknowledged,
      outstanding,
      quarantined,
      unverifiedIntents,
      missingNotices,
      missingObligations,
      acknowledgedWithoutReceipt
    );
  }

  private BigInteger amount(
    String sql,
    Object... args
  ) {

    BigDecimal value = jdbc.queryForObject(
      sql,
      BigDecimal.class,
      args
    );

    return value.toBigIntegerExact();
  }

  private long count(
    String sql,
    Object... args
  ) {

    Long value = jdbc.queryForObject(
      sql,
      Long.class,
      args
    );

    return value;
  }

  private record Cursor(
    long nextBlock,
    boolean halted
  ) {}
}

