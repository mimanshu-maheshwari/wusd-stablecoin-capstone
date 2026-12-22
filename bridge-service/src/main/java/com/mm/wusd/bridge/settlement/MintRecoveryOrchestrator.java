package com.mm.wusd.bridge.settlement;

import java.math.BigInteger;
import java.util.List;

import com.mm.wusd.bridge.besu.*;
import com.mm.wusd.bridge.besu.nonce.AttemptBroadcaster;
import com.mm.wusd.bridge.besu.nonce.DistributedNonceAllocator;
import com.mm.wusd.bridge.outbox.MintWorkClaim;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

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

  public MintRecoveryOrchestrator(JdbcTemplate jdbc, BesuRpcClient rpc, MintIntentRepository intents,
      DistributedNonceAllocator nonces,
      WusdMintSigningService signing, AttemptBroadcaster broadcaster, WusdMintVerifier verifier,
      FencedMintFinalizer finalizer,
      @Value("${wusd.mint.contract-address:}") String contract,
      @Value("${wusd.mint.signer-address:}") String signer,
      @Value("${wusd.mint.chain-id:1337}") long chainId,
      @Value("${wusd.mint.gas-limit:250000}") BigInteger gasLimit) {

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

  public String resume(MintWorkClaim claim, String developmentPrivateKey) {
    if (contract.isBlank() || signer.isBlank() || rpc.chainId() != chainId) {
      throw new IllegalStateException("Invalid mint deployment configuration");
    }

    var intent = intents.prepare(claim, chainId, contract);
    List<Attempt> attempts = loadAttempts(claim.id());

    for (Attempt attempt : attempts) {
      var receipt = rpc.receipt(attempt.hash());

      if (receipt.isNull()) {
        continue;
      }

      String status = receipt.path("status").asString();

      if ("0x0".equals(status)) {
        return "REVERTED_REQUIRES_REVIEW";
      }

      if (!"0x1".equals(status)) {
        return "UNKNOWN_RECEIPT_STATUS";
      }

      ExpectedMint expected = new ExpectedMint(claim.id(), chainId, attempt.hash(), attempt.signer(), attempt.nonce(),
          intent.contract(), intent.depositKey(), intent.recipient(), intent.amountUnits());

      VerifiedMint verified = verifier.verify(expected);

      return finalizer.finalizeMint(claim, verified) ? "MINT_FINALIZED" : "LEASE_LOST";
    }

    if (!attempts.isEmpty()) {
      if (attempts.size() != 1) {
        return "MULTIPLE_ATTEMPTS_REQUIRE_REVIEW";
      }

      Attempt attempt = attempts.getFirst();

      if (!List.of("SIGNED", "SUBMITTED", "BROADCAST_UNKNOWN").contains(attempt.status())
          || !List.of("SIGNED", "SUBMITTED", "BROADCAST_UNKNOWN").contains(attempt.reservationStatus())) {
        return "NONCE_REQUIRES_REVIEW";
      }

      if (!rpc.transactionByHash(attempt.hash()).isNull()) {
        return "AWAIT_RECEIPT";
      }

      if (rpc.transactionCount(attempt.signer(), "latest").compareTo(attempt.nonce()) > 0) {
        return "NONCE_REQUIRES_REVIEW";
      }

      // Existing signed bytes, existing nonce, existing transaction hash.
      return broadcaster.broadcast(claim, attempt.id());
    }

    nonces.reserve(claim, chainId, signer);

    BigInteger gasPrice = rpc.gasPrice();
    var signed = signing.signFirst(claim, developmentPrivateKey, gasPrice, gasLimit);

    return broadcaster.broadcast(claim, signed.attemptId());
  }

  private List<Attempt> loadAttempts(long outboxId) {
    return jdbc.query("""
        SELECT a.id, a.transaction_hash, a.status, r.status AS reservation_status, r.signer_address, r.account_nonce
        FROM signed_transaction_attempt a
        JOIN signer_nonce_reservation r ON r.id = a.reservation_id
        WHERE r.outbox_id = ?
        ORDER BY a.attempt_number DESC
        """,
        (rs, row) -> new Attempt(rs.getLong("id"), rs.getString("transaction_hash"), rs.getString("signer_address"),
            rs.getBigDecimal("account_nonce").toBigIntegerExact(), rs.getString("status"),
            rs.getString("reservation_status")),
        outboxId);
  }

  private record Attempt(long id, String hash, String signer, BigInteger nonce, String status,
      String reservationStatus) {
  }
}
