
package com.mm.wusd.bridge.settlement;

import com.mm.wusd.bridge.besu.VerifiedMint;
import com.mm.wusd.bridge.outbox.MintWorkClaim;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigInteger;
import java.util.List;
import java.util.Locale;

@Service
public class FencedMintFinalizer {

  private final JdbcTemplate jdbc;

  public FencedMintFinalizer(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  private static boolean same(String a, String b) {
    return a != null && a.equalsIgnoreCase(b);
  }

  private static String lower(String value) {
    return value.toLowerCase(Locale.ROOT);
  }

  @Transactional
  public boolean finalizeMint(
    MintWorkClaim claim,
    VerifiedMint verified
  ) {

    if (claim.id() != verified.outboxId()) {
      throw new IllegalArgumentException(
        "Outbox ID mismatch"
      );
    }

    // 1. Lock current work ownership.
    List<Long> current = jdbc.query(
      """
        SELECT id
        FROM mint_outbox
        WHERE id = ?
          AND status = 'CLAIMED'
          AND claimed_by = ?
          AND lease_token = ?
          AND lease_expires_at > now()
        FOR UPDATE
        """,
      (rs, row) -> rs.getLong(1),
      claim.id(),
      claim.claimedBy(),
      claim.leaseToken()
    );

    if (current.isEmpty()) {
      return false;
    }

    // 2. Load the original immutable business intent.
    Intent intent = jdbc.query(
      """
        SELECT deposit_id, chain_id,
               contract_address, deposit_key,
               recipient, amount_units
        FROM mint_intent
        WHERE outbox_id = ?
        FOR UPDATE
        """,
      (rs, row) -> new Intent(
        rs.getString("deposit_id"),
        rs.getLong("chain_id"),
        rs.getString("contract_address"),
        rs.getString("deposit_key"),
        rs.getString("recipient"),
        rs.getBigDecimal("amount_units")
          .toBigIntegerExact()
      ),
      claim.id()
    ).stream().findFirst().orElseThrow(
      () -> new IllegalStateException(
        "Immutable mint intent missing"
      )
    );

    if (intent.chainId() != verified.chainId()
        || !same(intent.contract(), verified.contract())
        || !same(intent.depositKey(), verified.depositKey())
        || !same(intent.recipient(), verified.recipient())
        || !intent.amount().equals(verified.amountUnits())) {

      throw new IllegalStateException(
        "Verified mint differs from original intent"
      );
    }

    // 3. The hash must belong to a signed attempt
    // under this exact outbox job.
    Long matches = jdbc.queryForObject(
      """
        SELECT COUNT(*)
        FROM signed_transaction_attempt a
        JOIN signer_nonce_reservation r
          ON r.id = a.reservation_id
        WHERE r.outbox_id = ?
          AND r.chain_id = ?
          AND a.transaction_hash = ?
        """,
      Long.class,
      claim.id(),
      verified.chainId(),
      verified.transactionHash()
    );

    if (matches == null || matches != 1) {
      throw new IllegalStateException(
        "Transaction hash not registered for this job"
      );
    }

    // 4. Persist evidence. Unique constraints reject
    // contradictory or duplicate settlement evidence.
    int evidence = jdbc.update(
      """
        INSERT INTO mint_verification (
            outbox_id, transaction_hash,
            block_hash, block_number, log_index,
            chain_id, contract_address,
            deposit_key, recipient, amount_units
        )
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        ON CONFLICT (outbox_id) DO NOTHING
        """,
      claim.id(),
      lower(verified.transactionHash()),
      lower(verified.blockHash()),
      verified.blockNumber(),
      verified.logIndex(),
      verified.chainId(),
      lower(verified.contract()),
      lower(verified.depositKey()),
      lower(verified.recipient()),
      verified.amountUnits()
    );

    if (evidence != 1) {
      throw new IllegalStateException(
        "Mint verification already exists; reconcile it"
      );
    }

    // 5. Advance the business state.
    // Adapt this predicate to your V1-V4 state machine.
    int updated = jdbc.update(
      """
        UPDATE mint_operations
        SET status = 'MINTED'
        WHERE deposit_id = ?
          AND status IN (
              'RECEIVED',
              'VALIDATED',
              'MINTING'
          )
        """,
      intent.depositId()
    );

    if (updated != 1) {
      throw new IllegalStateException(
        "Deposit cannot transition to MINTED"
      );
    }

    // 6. Complete the outbox using the same token.
    int completed = jdbc.update(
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

    if (completed != 1) {
      throw new IllegalStateException(
        "Lost lease during finalization"
      );
    }

    // 7. Persist Core Banking acknowledgment intent.
    // Every retry uses this exact identity.
    jdbc.update(
      """
        INSERT INTO core_banking_settlement_notice (
            deposit_id,
            mint_outbox_id,
            transaction_hash,
            chain_id,
            contract_address,
            deposit_key,
            recipient,
            amount_units,
            idempotency_key
        )
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
        """,
      intent.depositId(),
      claim.id(),
      lower(verified.transactionHash()),
      verified.chainId(),
      lower(verified.contract()),
      lower(verified.depositKey()),
      lower(verified.recipient()),
      verified.amountUnits(),
      "wusd-mint:" + intent.depositId()
    );

    return true;
  }

  private record Intent(
    String depositId,
    long chainId,
    String contract,
    String depositKey,
    String recipient,
    BigInteger amount
  ) {}
}

