package com.mm.wusd.bridge.burn;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.List;
import java.util.Locale;

@Repository
public class PayoutRepository {

  private final JdbcTemplate jdbc;

  public PayoutRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public record PayoutClaim(
    long id,
    String payoutId,
    BurnEvent burn,
    String bankDestinationToken,
    String worker,
    long leaseToken
  ) {}

  @Transactional
  public List<PayoutClaim> claim(String worker, int batchSize, Duration lease) {

    if (
      worker == null || worker.isBlank()
      || batchSize < 1 || batchSize > 100
      || lease.isZero() || lease.isNegative() || lease.getNano() != 0
    ) {
      throw new IllegalArgumentException("Invalid payout claim");
    }

    return jdbc.query(
      """
        WITH available AS (
            SELECT p.id
            FROM fiat_payout_obligation p
            JOIN burn_event_inbox b
              ON b.id = p.burn_event_id
            JOIN redemption_authorization a
              ON a.id = p.authorization_id
            JOIN burn_scan_cursor c
              ON c.chain_id = b.chain_id
             AND c.contract_address =
                 b.contract_address
            WHERE c.halted_reason IS NULL
              AND a.status = 'AUTHORIZED'
              AND (
                  (
                      p.status = 'READY'
                      AND p.next_attempt_at <= now()
                  )
                  OR (
                      p.status = 'CLAIMED'
                      AND p.lease_expires_at <= now()
                  )
              )
            ORDER BY p.id
            FOR UPDATE OF p SKIP LOCKED
            LIMIT ?
        )
        UPDATE fiat_payout_obligation p
        SET status = 'CLAIMED',
            claimed_by = ?,
            lease_token = p.lease_token + 1,
            lease_expires_at =
                now() + (? * INTERVAL '1 second'),
            attempt_count = p.attempt_count + 1,
            updated_at = now()
        FROM available
        WHERE p.id = available.id
        RETURNING p.id
        """, (rs, row) -> rs.getLong(1), batchSize, worker, lease.getSeconds()
    ).stream().map(id -> loadClaim(id, worker)).toList();
  }

  private PayoutClaim loadClaim(long id, String worker) {

    return jdbc.query(
      """
        SELECT
            p.id,
            p.payout_id,
            p.bank_destination_token,
            p.claimed_by,
            p.lease_token,
            b.chain_id,
            b.contract_address,
            b.block_number,
            b.block_hash,
            b.transaction_hash,
            b.log_index,
            b.burn_id,
            b.wallet_address,
            b.payout_reference,
            b.amount_units
        FROM fiat_payout_obligation p
        JOIN burn_event_inbox b
          ON b.id = p.burn_event_id
        WHERE p.id = ?
          AND p.claimed_by = ?
        """, (rs, row) -> new PayoutClaim(
        rs.getLong("id"), rs.getString("payout_id"), new BurnEvent(
        rs.getLong("chain_id"), rs.getString("contract_address"),
        rs.getLong("block_number"), rs.getString("block_hash"),
        rs.getString("transaction_hash"), rs.getLong("log_index"),
        rs.getString("burn_id"), rs.getString("wallet_address"),
        rs.getString("payout_reference"),
        rs.getBigDecimal("amount_units").toBigIntegerExact()
      ), rs.getString("bank_destination_token"), rs.getString("claimed_by"),
        rs.getLong("lease_token")
      ), id, worker
    ).stream().findFirst().orElseThrow();
  }

  public boolean stillOwned(PayoutClaim claim) {

    Integer count = jdbc.queryForObject(
      """
        SELECT COUNT(*)
        FROM fiat_payout_obligation
        WHERE id = ?
          AND status = 'CLAIMED'
          AND claimed_by = ?
          AND lease_token = ?
          AND lease_expires_at > now()
        """, Integer.class, claim.id(), claim.worker(), claim.leaseToken()
    );

    return count != null && count == 1;
  }

  public boolean markAcknowledged(PayoutClaim claim, String bankReceiptId) {

    if (bankReceiptId == null || bankReceiptId.isBlank()) {
      throw new IllegalArgumentException("Missing bank settlement receipt");
    }

    return jdbc.update(
      """
        UPDATE fiat_payout_obligation
        SET status = 'ACKED',
            claimed_by = NULL,
            lease_expires_at = NULL,
            bank_receipt_id = ?,
            acknowledged_at = now(),
            last_error = NULL,
            updated_at = now()
        WHERE id = ?
          AND status = 'CLAIMED'
          AND claimed_by = ?
          AND lease_token = ?
          AND lease_expires_at > now()
        """, bankReceiptId, claim.id(), claim.worker(), claim.leaseToken()
    ) == 1;
  }

  public boolean retry(PayoutClaim claim, String reason) {

    return jdbc.update(
      """
        UPDATE fiat_payout_obligation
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
        """, reason, claim.id(), claim.worker(), claim.leaseToken()
    ) == 1;
  }

  public String storedBlockHash(
    long chainId,
    String contract,
    long blockNumber
  ) {

    return jdbc.query(
      """
        SELECT block_hash
        FROM burn_indexed_block
        WHERE chain_id = ?
          AND contract_address = ?
          AND block_number = ?
        """,
      (rs, row) -> rs.getString(1),
      chainId,
      contract.toLowerCase(Locale.ROOT),
      blockNumber
    ).stream().findFirst().orElse(null);
  }

}
