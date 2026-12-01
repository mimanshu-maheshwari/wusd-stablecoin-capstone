package com.mm.wusd.bridge.besu;

import com.mm.wusd.bridge.outbox.MintWorkClaim;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigInteger;
import java.util.List;
import java.util.Locale;

@Repository
public class MintIntentRepository {

  private final JdbcTemplate jdbc;

  public MintIntentRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  private void requireCurrentLease(MintWorkClaim claim) {

    var valid = jdbc.query(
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

    if (valid.size() != 1) {
      throw new IllegalStateException("Stale or expired mint-work lease");
    }
  }

  @Transactional
  public MintIntent prepare(
    MintWorkClaim claim, long chainId,
    String contractAddress
  ) {
    requireCurrentLease(claim);
    List<MintIntent> existing = jdbc.query(
      """
        SELECT *
        FROM mint_intent
        WHERE outbox_id = ?
        """, this::map, claim.id()
    );

    if (!existing.isEmpty()) {
      MintIntent intent = existing.getFirst();

      require(
        intent.chainId() == chainId && intent.contract().equalsIgnoreCase(
          contractAddress), "Intent already bound to another deployment"
      );

      return intent;
    }

    var rows = jdbc.query(
      """
        SELECT
            m.deposit_id,
            m.wallet_address,
            m.amount_units
        FROM mint_outbox o
        JOIN mint_operations m
          ON m.deposit_id = o.deposit_id
        WHERE o.id = ?
          AND o.status = 'CLAIMED'
          AND o.claimed_by = ?
          AND o.lease_token = ?
          AND o.lease_expires_at > now()
        FOR UPDATE OF o
        """,
      (rs, row) -> new DepositSnapshot(
        rs.getString("deposit_id"), rs.getString("wallet_address"),
        rs.getBigDecimal("amount_units").toBigIntegerExact()
      ), claim.id(), claim.claimedBy(), claim.leaseToken()
    );

    require(rows.size() == 1, "No valid current outbox claim");
    DepositSnapshot deposit = rows.getFirst();

    require(deposit.amountUnits().signum() > 0, "Invalid deposit amount");
    String key = WusdAbi.depositKey(deposit.depositId());

    jdbc.update(
      """
        INSERT INTO mint_intent (
            outbox_id,
            deposit_id,
            chain_id,
            contract_address,
            deposit_key,
            recipient,
            amount_units
        )
        VALUES (?, ?, ?, ?, ?, ?, ?)
        """, claim.id(), deposit.depositId(), chainId,
      contractAddress.toLowerCase(Locale.ROOT), key.toLowerCase(Locale.ROOT),
      deposit.walletAddress().toLowerCase(Locale.ROOT), deposit.amountUnits()
    );

    return find(claim.id());
  }

  public MintIntent find(long outboxId) {
    return jdbc.query(
      """
        SELECT *
        FROM mint_intent
        WHERE outbox_id = ?
        """, this::map, outboxId
    ).stream().findFirst().orElseThrow(
      () -> new IllegalStateException("Mint intent not found"));
  }

  private MintIntent map(java.sql.ResultSet rs, int index)
    throws java.sql.SQLException {

    return new MintIntent(
      rs.getLong("outbox_id"), rs.getString("deposit_id"),
      rs.getLong("chain_id"), rs.getString("contract_address"),
      rs.getString("deposit_key"), rs.getString("recipient"),
      rs.getBigDecimal("amount_units").toBigIntegerExact()
    );
  }

  private static void require(boolean value, String message) {
    if (!value) {
      throw new IllegalStateException(message);
    }
  }

  private record DepositSnapshot(
    String depositId, String walletAddress, BigInteger amountUnits
  ) {}

  public record MintIntent(
    long outboxId, String depositId, long chainId, String contract,
    String depositKey, String recipient, BigInteger amountUnits
  ) {}
}

