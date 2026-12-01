package com.mm.wusd.bridge.settlement;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.List;

@Repository
public class CoreBankingNoticeRepository {

  private final JdbcTemplate jdbc;

  public CoreBankingNoticeRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Transactional
  public List<SettlementNotice> claim(
    String workerId,
    int batchSize,
    Duration lease
  ) {

    if (workerId == null || workerId.isBlank()
        || workerId.length() > 128
        || batchSize < 1 || batchSize > 100
        || lease == null
        || lease.isNegative()
        || lease.isZero()
        || lease.getNano() != 0) {
      throw new IllegalArgumentException(
        "Invalid notice claim arguments"
      );
    }

    return jdbc.query(
      """
        WITH available AS (
            SELECT id
            FROM core_banking_settlement_notice
            WHERE (
                status = 'READY'
                AND next_attempt_at <= now()
            )
            OR (
                status = 'CLAIMED'
                AND lease_expires_at <= now()
            )
            ORDER BY next_attempt_at, id
            FOR UPDATE SKIP LOCKED
            LIMIT ?
        )
        UPDATE core_banking_settlement_notice n
        SET status = 'CLAIMED',
            claimed_by = ?,
            lease_token = n.lease_token + 1,
            lease_expires_at =
                now() + (? * INTERVAL '1 second'),
            attempt_count = n.attempt_count + 1,
            updated_at = now()
        FROM available
        WHERE n.id = available.id
        RETURNING n.*
        """,
      (rs, row) -> new SettlementNotice(
        rs.getLong("id"),
        rs.getString("deposit_id"),
        rs.getString("idempotency_key"),
        rs.getString("transaction_hash"),
        rs.getLong("chain_id"),
        rs.getString("contract_address"),
        rs.getString("deposit_key"),
        rs.getString("recipient"),
        rs.getBigDecimal("amount_units")
          .toBigIntegerExact(),
        rs.getString("claimed_by"),
        rs.getLong("lease_token")
      ),
      batchSize,
      workerId,
      lease.getSeconds()
    );
  }

  public boolean markAcknowledged(SettlementNotice notice) {

    return jdbc.update(
      """
        UPDATE core_banking_settlement_notice
        SET status = 'ACKED',
            claimed_by = NULL,
            lease_expires_at = NULL,
            acknowledged_at = now(),
            last_error = NULL,
            updated_at = now()
        WHERE id = ?
          AND status = 'CLAIMED'
          AND claimed_by = ?
          AND lease_token = ?
          AND lease_expires_at > now()
        """,
      notice.id(),
      notice.claimedBy(),
      notice.leaseToken()
    ) == 1;
  }

  public boolean scheduleRetry(
    SettlementNotice notice,
    String error
  ) {

    return jdbc.update(
      """
        UPDATE core_banking_settlement_notice
        SET status = 'READY',
            claimed_by = NULL,
            lease_expires_at = NULL,
            next_attempt_at =
                now() + INTERVAL '10 seconds',
            last_error = ?,
            updated_at = now()
        WHERE id = ?
          AND status = 'CLAIMED'
          AND claimed_by = ?
          AND lease_token = ?
          AND lease_expires_at > now()
        """,
      error,
      notice.id(),
      notice.claimedBy(),
      notice.leaseToken()
    ) == 1;
  }
}
