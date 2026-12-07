
package com.mm.wusd.bridge.settlement;

import com.mm.wusd.bridge.besu.*;
import com.mm.wusd.bridge.besu.nonce.AttemptBroadcaster;
import com.mm.wusd.bridge.besu.nonce.DistributedNonceAllocator;
import com.mm.wusd.bridge.outbox.MintWorkClaim;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigInteger;
import java.util.List;

@Service
public class MintRecoveryOrchestrator {

  private final JdbcTemplate jdbc;
  private final BesuRpcClient rpc;
  private final MintIntentRepository intents;
  private final DistributedNonceAllocator nonces;
  private final WusdMintSigningService signing;
  private final AttemptBroadcaster broadcaster;
  private final WusdMintVerifier verifier;
  private final FencedMintFinalizer finalizer;

  private final String contract;
  private final String signer;
  private final long chainId;
  private final BigInteger gasLimit;

  public MintRecoveryOrchestrator(
    JdbcTemplate jdbc,
    BesuRpcClient rpc,
    MintIntentRepository intents,
    DistributedNonceAllocator nonces,
    WusdMintSigningService signing,
    AttemptBroadcaster broadcaster,
    WusdMintVerifier verifier,
    FencedMintFinalizer finalizer,
    @Value("${wusd.mint.contract-address:}")
    String contract,
    @Value("${wusd.mint.signer-address:}")
    String signer,
    @Value("${wusd.mint.chain-id:1337}")
    long chainId,
    @Value("${wusd.mint.gas-limit:250000}")
    BigInteger gasLimit
  ) {

    this.jdbc = jdbc;
    this.rpc = rpc;
    this.intents = intents;
    this.nonces = nonces;
    this.signing = signing;
    this.broadcaster = broadcaster;
    this.verifier = verifier;
    this.finalizer = finalizer;

    this.contract = contract;
    this.signer = signer;
    this.chainId = chainId;
    this.gasLimit = gasLimit;
  }

  // External RPC occurs outside database transactions.
  public String resume(
    MintWorkClaim claim,
    String developmentPrivateKey
  ) {

    if (contract.isBlank() || signer.isBlank()) {
      throw new IllegalStateException(
        "Mint contract or signer not configured"
      );
    }

    if (rpc.chainId() != chainId) {
      throw new IllegalStateException(
        "Unexpected Besu chain ID"
      );
    }

    // Create/recover immutable intent.
    var intent = intents.prepare(
      claim,
      chainId,
      contract
    );

    // First inspect ANY already-persisted signed attempts.
    List<Attempt> attempts =
      loadAttempts(claim.id());

    for (Attempt attempt : attempts) {

      var receipt = rpc.receipt(attempt.hash());

      if (receipt.isNull()) {
        continue;
      }

      if (!"0x1".equals(
        receipt.path("status").asString())) {
        continue;
      }

      ExpectedMint expected = new ExpectedMint(
        claim.id(),
        chainId,
        attempt.hash(),
        attempt.signer(),
        attempt.nonce(),
        intent.contract(),
        intent.depositKey(),
        intent.recipient(),
        intent.amountUnits()
      );

      // A successful receipt is not sufficient.
      // The verifier validates calldata,
      // contract, event, recipient and amount.
      VerifiedMint verified =
        verifier.verify(expected);

      return finalizer.finalizeMint(
        claim,
        verified
      ) ? "MINT_FINALIZED" : "LEASE_LOST";
    }

    // If there was an earlier attempt, do not
    // allocate a new nonce or automatically replace it.
    if (!attempts.isEmpty()) {

      boolean unresolved = attempts.stream()
                                   .anyMatch(a ->
                                               !"SIGNED".equals(a.status()));

      if (unresolved) {
        return "AWAIT_RECONCILIATION";
      }

      // An existing SIGNED attempt must be used
      // rather than creating a different signature.
      return broadcaster.broadcast(
        claim,
        attempts.getFirst().id()
      );
    }

    // No signed attempts. Allocate or recover
    // this job's original nonce.
    nonces.reserve(
      claim,
      chainId,
      signer
    );

    // This development signer is intentionally
    // passed explicitly, not read from the database.
    // Replace it with an isolated signer integration
    // before production.
    BigInteger gasPrice = rpc.gasPrice();

    var signed = signing.signFirst(
      claim,
      developmentPrivateKey,
      gasPrice,
      gasLimit
    );

    return broadcaster.broadcast(
      claim,
      signed.attemptId()
    );
  }

  private List<Attempt> loadAttempts(long outboxId) {

    return jdbc.query(
      """
        SELECT a.id,
               a.transaction_hash,
               a.status,
               r.signer_address,
               r.account_nonce
        FROM signed_transaction_attempt a
        JOIN signer_nonce_reservation r
          ON r.id = a.reservation_id
        WHERE r.outbox_id = ?
        ORDER BY a.attempt_number DESC
        """,
      (rs, row) -> new Attempt(
        rs.getLong("id"),
        rs.getString("transaction_hash"),
        rs.getString("status"),
        rs.getString("signer_address"),
        rs.getBigDecimal("account_nonce")
          .toBigIntegerExact()
      ),
      outboxId
    );
  }

  private record Attempt(
    long id,
    String hash,
    String status,
    String signer,
    BigInteger nonce
  ) {}
}

