package com.mm.wusd.bridge.besu;

import com.mm.wusd.bridge.outbox.MintWorkClaim;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.web3j.crypto.Credentials;
import org.web3j.crypto.Hash;
import org.web3j.crypto.RawTransaction;
import org.web3j.crypto.TransactionEncoder;
import org.web3j.utils.Numeric;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Locale;

@Service
public class WusdMintSigningService {

  private final JdbcTemplate jdbc;
  private final MintIntentRepository intents;

  public WusdMintSigningService(
    JdbcTemplate jdbc,
    MintIntentRepository intents
  ) {

    this.jdbc = jdbc;
    this.intents = intents;
  }

  @Transactional
  public SignedMint signFirst(
    MintWorkClaim claim, String privateKey, BigInteger gasPriceWei,
    BigInteger gasLimit
  ) {

    requireCurrentLease(claim);

    var intent = intents.find(claim.id());

    var reservations = jdbc.query(
      """
        SELECT id, chain_id, signer_address,
               account_nonce, status
        FROM signer_nonce_reservation
        WHERE outbox_id = ?
        FOR UPDATE
        """, (rs, row) -> new Reservation(
        rs.getLong("id"), rs.getLong("chain_id"),
        rs.getString("signer_address"),
        rs.getBigDecimal("account_nonce").toBigIntegerExact(),
        rs.getString("status")
      ), claim.id()
    );

    if (reservations.size() != 1) {
      throw new IllegalStateException("Missing nonce reservation");
    }

    Reservation reservation = reservations.getFirst();

    if (reservation.chainId() != intent.chainId()) {
      throw new IllegalStateException("Reservation chain mismatch");
    }

    Credentials credentials = Credentials.create(privateKey);

    if (!credentials.getAddress().equalsIgnoreCase(reservation.signer())) {

      throw new IllegalStateException("Wrong signing credential");
    }

    String calldata = WusdAbi.encodeMint(
      intent.depositKey(),
      intent.recipient(),
      intent.amountUnits()
    );

    var existing = jdbc.query(
      """
        SELECT id, transaction_hash, signed_raw_tx,
               recipient, value_wei, calldata
        FROM signed_transaction_attempt
        WHERE reservation_id = ?
        ORDER BY attempt_number
        """, (rs, row) -> new SignedMint(
        rs.getLong("id"), rs.getString("transaction_hash"),
        rs.getString("signed_raw_tx"), rs.getString("recipient"),
        rs.getBigDecimal("value_wei").toBigIntegerExact(),
        rs.getString("calldata")
      ), reservation.id()
    );

    if (!existing.isEmpty()) {

      SignedMint prior = existing.getFirst();

      if (!prior.destination().equalsIgnoreCase(
        intent.contract()) || prior.valueWei().signum() != 0 || !prior.calldata().equalsIgnoreCase(
        calldata)) {

        throw new IllegalStateException(
          "Existing signed attempt has different intent");
      }

      return prior;
    }

    if (!"RESERVED".equals(reservation.status())) {
      throw new IllegalStateException(
        "Reservation cannot create first signature");
    }

    if (gasPriceWei.signum() < 0 || gasLimit.signum() <= 0) {

      throw new IllegalArgumentException("Invalid gas parameters");
    }

    RawTransaction unsigned = RawTransaction.createTransaction(
      reservation.nonce(), gasPriceWei, gasLimit, intent.contract(),
      BigInteger.ZERO, calldata
    );

    byte[] raw = TransactionEncoder.signMessage(
      unsigned, intent.chainId(),
      credentials
    );

    String rawHex = Numeric.toHexString(raw);

    String transactionHash = Numeric.toHexString(Hash.sha3(raw)).toLowerCase(
      Locale.ROOT);

    SignedMint signed = jdbc.queryForObject(
      """
        INSERT INTO signed_transaction_attempt (
            reservation_id,
            attempt_number,
            transaction_hash,
            signed_raw_tx,
            recipient,
            value_wei,
            gas_limit,
            gas_price_wei,
            calldata
        )
        VALUES (?, 1, ?, ?, ?, 0, ?, ?, ?)
        RETURNING id
        """, (rs, row) -> new SignedMint(
        rs.getLong("id"), transactionHash, rawHex, intent.contract(),
        BigInteger.ZERO, calldata
      ), reservation.id(), transactionHash, rawHex,
      intent.contract().toLowerCase(Locale.ROOT), new BigDecimal(gasLimit),
      new BigDecimal(gasPriceWei), calldata
    );

    jdbc.update(
      """
        UPDATE signer_nonce_reservation
        SET status = 'SIGNED',
            updated_at = now()
        WHERE id = ?
          AND status = 'RESERVED'
        """, reservation.id()
    );

    return signed;
  }

  private void requireCurrentLease(
    MintWorkClaim claim
  ) {

    var ids = jdbc.query(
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

    if (ids.size() != 1) {
      throw new IllegalStateException("Outbox lease expired or fenced");
    }
  }

  private record Reservation(
    long id, long chainId, String signer, BigInteger nonce, String status
  ) {}

  public record SignedMint(
    long attemptId, String transactionHash, String signedRawTx,
    String destination, BigInteger valueWei, String calldata
  ) {}
}

