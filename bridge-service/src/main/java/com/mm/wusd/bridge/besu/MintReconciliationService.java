package com.mm.wusd.bridge.besu;

import com.mm.wusd.bridge.outbox.MintWorkClaim;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class MintReconciliationService {

  private final JdbcTemplate jdbc;
  private final WusdMintVerifier verifier;
  private final MintSettlementRepository settlement;

  public MintReconciliationService(
    JdbcTemplate jdbc, WusdMintVerifier verifier,
    MintSettlementRepository settlement
  ) {

    this.jdbc = jdbc;
    this.verifier = verifier;
    this.settlement = settlement;
  }

  // No @Transactional: includes external RPC.
  public boolean reconcile(MintWorkClaim claim, String transactionHash) {

    ExpectedMint expected = jdbc.query(
      """
        SELECT
            i.outbox_id,
            i.chain_id,
            i.contract_address,
            i.deposit_key,
            i.recipient,
            i.amount_units,
            r.signer_address,
            r.account_nonce
        FROM mint_intent i
        JOIN signer_nonce_reservation r
          ON r.outbox_id = i.outbox_id
        JOIN signed_transaction_attempt a
          ON a.reservation_id = r.id
        WHERE i.outbox_id = ?
          AND a.transaction_hash = ?
        """, (rs, row) -> new ExpectedMint(
        rs.getLong("outbox_id"), rs.getLong("chain_id"), transactionHash,
        rs.getString("signer_address"),
        rs.getBigDecimal("account_nonce").toBigIntegerExact(),
        rs.getString("contract_address"), rs.getString("deposit_key"),
        rs.getString("recipient"),
        rs.getBigDecimal("amount_units").toBigIntegerExact()
      ), claim.id(), transactionHash
    ).stream().findFirst().orElseThrow(() -> new IllegalStateException(
      "Transaction is not a known mint attempt"));

    VerifiedMint verified = verifier.verify(expected);

    return settlement.recordVerified(claim, verified);
  }
}