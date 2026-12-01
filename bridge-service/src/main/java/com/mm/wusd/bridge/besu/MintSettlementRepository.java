package com.mm.wusd.bridge.besu;

import com.mm.wusd.bridge.outbox.MintWorkClaim;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Repository
public class MintSettlementRepository {

  private final JdbcTemplate jdbc;

  public MintSettlementRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Transactional
  public boolean recordVerified(MintWorkClaim claim, VerifiedMint verified) {

    if (claim.id() != verified.outboxId()) {
      throw new IllegalArgumentException("Verified work ID mismatch");
    }

    List<Long> currentLease = jdbc.query(
      """
        SELECT id
        FROM mint_outbox
        WHERE id = ?
          AND status = 'CLAIMED'
          AND claimed_by = ?
          AND lease_token = ?
          AND lease_expires_at > now()
        FOR UPDATE
        """, (rs, row) -> rs.getLong(1), claim.id(), claim.claimedBy(),
      claim.leaseToken()
    );

    if (currentLease.isEmpty()) {
      return false;
    }

    var intent = jdbc.query(
      """
        SELECT chain_id, contract_address,
               deposit_key, recipient, amount_units
        FROM mint_intent
        WHERE outbox_id = ?
        """, (rs, row) -> new IntentSnapshot(
        rs.getLong("chain_id"), rs.getString("contract_address"),
        rs.getString("deposit_key"), rs.getString("recipient"),
        rs.getBigDecimal("amount_units").toBigIntegerExact()
      ), claim.id()
    );

    if (intent.size() != 1) {
      throw new IllegalStateException("Mint intent missing");
    }

    IntentSnapshot expected = intent.getFirst();

    if (expected.chainId() != verified.chainId() || !expected.contract().equalsIgnoreCase(
      verified.contract()) || !expected.depositKey().equalsIgnoreCase(
      verified.depositKey()) || !expected.recipient().equalsIgnoreCase(
      verified.recipient()) || !expected.amount().equals(
      verified.amountUnits())) {

      throw new IllegalStateException(
        "Verified result differs from mint intent");
    }

    // The verified transaction must be one of
    // this outbox job's durable signed attempts.
    Long attemptCount = jdbc.queryForObject(
      """
        SELECT COUNT(*)
        FROM signed_transaction_attempt a
        JOIN signer_nonce_reservation r
          ON r.id = a.reservation_id
        WHERE r.outbox_id = ?
          AND r.chain_id = ?
          AND a.transaction_hash = ?
        """, Long.class, claim.id(), verified.chainId(),
      verified.transactionHash()
    );

    if (attemptCount == null || attemptCount != 1) {
      throw new IllegalStateException(
        "Verified transaction is not a signed attempt");
    }

    int inserted = jdbc.update(
      """
        INSERT INTO mint_verification (
            outbox_id,
            transaction_hash,
            block_hash,
            block_number,
            log_index,
            chain_id,
            contract_address,
            deposit_key,
            recipient,
            amount_units
        )
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        ON CONFLICT (outbox_id) DO NOTHING
        """, claim.id(), verified.transactionHash(), verified.blockHash(),
      verified.blockNumber(), verified.logIndex(), verified.chainId(),
      verified.contract(), verified.depositKey(), verified.recipient(),
      verified.amountUnits()
    );

    if (inserted == 1) {
      int finished = jdbc.update(
        """
        UPDATE mint_outbox
        SET status = 'VERIFIED',
            claimed_by = NULL,
            lease_expires_at = NULL,
            completed_at = now(),
            updated_at = now()
        WHERE id = ?
          AND status = 'CLAIMED'
          AND claimed_by = ?
          AND lease_token = ?
          AND lease_expires_at > now()
        """,
        claim.id(),
        claim.claimedBy(),
        claim.leaseToken()
      );

      if (finished != 1) {
        throw new IllegalStateException(
          "Outbox lease changed during verification"
        );
      }
    }

    return inserted == 1;
  }

  private record IntentSnapshot(
    long chainId, String contract, String depositKey, String recipient,
    java.math.BigInteger amount
  ) {}
}
