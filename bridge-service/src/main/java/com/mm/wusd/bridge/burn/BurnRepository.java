package com.mm.wusd.bridge.burn;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.List;
import java.util.Locale;

@Repository
public class BurnRepository {

  private final JdbcTemplate jdbc;

  public BurnRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public record CursorClaim(
    long chainId, String contract, long nextBlock, String worker, long token
  ) {}

  public record ScannedBlock(
    long number, String hash, String parentHash
  ) {}

  public void initialize(long chainId, String contract, long deploymentBlock) {

    if (deploymentBlock < 0) {
      throw new IllegalArgumentException("Invalid deployment block");
    }

    jdbc.update(
      """
        INSERT INTO burn_scan_cursor (
            chain_id,
            contract_address,
            deployment_block,
            next_block
        )
        VALUES (?, ?, ?, ?)
        ON CONFLICT (
            chain_id, contract_address
        ) DO NOTHING
        """, chainId, lower(contract), deploymentBlock, deploymentBlock
    );
  }

  @Transactional
  public CursorClaim claim(
    long chainId, String contract, String worker,
    Duration lease
  ) {

    if (worker == null || worker.isBlank() || lease.isZero() || lease.isNegative() || lease.getNano() != 0) {
      throw new IllegalArgumentException("Invalid scanner lease");
    }

    var result = jdbc.query(
      """
        WITH available AS (
            SELECT chain_id, contract_address
            FROM burn_scan_cursor
            WHERE chain_id = ?
              AND contract_address = ?
              AND halted_reason IS NULL
              AND (
                  lease_expires_at IS NULL
                  OR lease_expires_at <= now()
              )
            FOR UPDATE SKIP LOCKED
        )
        UPDATE burn_scan_cursor c
        SET claimed_by = ?,
            lease_token = c.lease_token + 1,
            lease_expires_at =
                now() + (? * INTERVAL '1 second'),
            updated_at = now()
        FROM available a
        WHERE c.chain_id = a.chain_id
          AND c.contract_address = a.contract_address
        RETURNING
            c.chain_id,
            c.contract_address,
            c.next_block,
            c.claimed_by,
            c.lease_token
        """, (rs, row) -> new CursorClaim(
        rs.getLong("chain_id"), rs.getString("contract_address"),
        rs.getLong("next_block"), rs.getString("claimed_by"),
        rs.getLong("lease_token")
      ), chainId, lower(contract), worker, lease.getSeconds()
    );

    return result.isEmpty() ? null : result.getFirst();
  }

  @Transactional
  public void commitBlock(
    CursorClaim claim, ScannedBlock block,
    List<BurnEvent> events
  ) {

    var current = jdbc.query(
      """
        SELECT next_block
        FROM burn_scan_cursor
        WHERE chain_id = ?
          AND contract_address = ?
          AND claimed_by = ?
          AND lease_token = ?
          AND lease_expires_at > now()
          AND halted_reason IS NULL
        FOR UPDATE
        """, (rs, row) -> rs.getLong(1), claim.chainId(), claim.contract(),
      claim.worker(), claim.token()
    );

    if (current.size() != 1 || current.getFirst() != block.number()) {
      throw new IllegalStateException("Stale scanner lease or block cursor");
    }

    if (block.number() > 0) {
      var previous = jdbc.query(
        """
          SELECT block_hash
          FROM burn_indexed_block
          WHERE chain_id = ?
            AND contract_address = ?
            AND block_number = ?
          """, (rs, row) -> rs.getString(1), claim.chainId(), claim.contract(),
        block.number() - 1
      );

      if (!previous.isEmpty() && !previous.getFirst().equalsIgnoreCase(
        block.parentHash())) {

        throw new IllegalStateException("BLOCK_PARENT_MISMATCH");
      }
    }

    jdbc.update(
      """
        INSERT INTO burn_indexed_block (
            chain_id, contract_address,
            block_number, block_hash, parent_hash
        )
        VALUES (?, ?, ?, ?, ?)
        ON CONFLICT (
            chain_id, contract_address, block_number
        ) DO NOTHING
        """, claim.chainId(), claim.contract(), block.number(),
      lower(block.hash()), lower(block.parentHash())
    );

    for (BurnEvent event : events) {
      saveEventAndEligibility(claim, block, event);
    }

    int advanced = jdbc.update(
      """
        UPDATE burn_scan_cursor
        SET next_block = next_block + 1,
            claimed_by = NULL,
            lease_expires_at = NULL,
            updated_at = now()
        WHERE chain_id = ?
          AND contract_address = ?
          AND next_block = ?
          AND claimed_by = ?
          AND lease_token = ?
          AND lease_expires_at > now()
          AND halted_reason IS NULL
        """, claim.chainId(), claim.contract(), block.number(), claim.worker(),
      claim.token()
    );

    if (advanced != 1) {
      throw new IllegalStateException("Lost scanner ownership before commit");
    }
  }

  private void saveEventAndEligibility(
    CursorClaim claim, ScannedBlock block,
    BurnEvent event
  ) {

    if (event.chainId() != claim.chainId() || !event.contract().equalsIgnoreCase(
      claim.contract()) || event.blockNumber() != block.number() || !event.blockHash().equalsIgnoreCase(
      block.hash())) {
      throw new IllegalStateException("Burn event does not belong to block");
    }

    Long eventId = jdbc.queryForObject(
      """
        INSERT INTO burn_event_inbox (
            chain_id,
            contract_address,
            block_number,
            block_hash,
            transaction_hash,
            log_index,
            burn_id,
            wallet_address,
            payout_reference,
            amount_units
        )
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        RETURNING id
        """, Long.class, event.chainId(), lower(event.contract()),
      event.blockNumber(), lower(event.blockHash()),
      lower(event.transactionHash()), event.logIndex(), lower(event.burnId()),
      lower(event.wallet()), lower(event.payoutReference()), event.amountUnits()
    );

    var authorization = jdbc.query(
      """
        SELECT id, bank_destination_token
        FROM redemption_authorization
        WHERE chain_id = ?
          AND contract_address = ?
          AND payout_reference = ?
          AND wallet_address = ?
          AND amount_units = ?
          AND status = 'AUTHORIZED'
        FOR UPDATE
        """, (rs, row) -> new Authorization(
        rs.getLong("id"), rs.getString(
        "bank_destination_token")
      ), event.chainId(), lower(event.contract()),
      lower(event.payoutReference()), lower(event.wallet()), event.amountUnits()
    );

    if (authorization.size() != 1) {
      jdbc.update(
        """
          UPDATE burn_event_inbox
          SET status = 'QUARANTINED',
              reason = 'BANK_AUTHORIZATION_MISMATCH'
          WHERE id = ?
          """, eventId
      );
      return;
    }

    Authorization auth = authorization.getFirst();

    String payoutId = "wusd-burn:" + event.chainId() + ":" + lower(
      event.contract()) + ":" + lower(event.burnId());

    jdbc.update(
      """
        INSERT INTO fiat_payout_obligation (
            burn_event_id,
            authorization_id,
            payout_id,
            bank_destination_token,
            amount_units
        )
        VALUES (?, ?, ?, ?, ?)
        """, eventId, auth.id(), payoutId, auth.bankDestinationToken(),
      event.amountUnits()
    );

    jdbc.update(
      """
        UPDATE burn_event_inbox
        SET status = 'ELIGIBLE'
        WHERE id = ?
        """, eventId
    );
  }

  public boolean halted(long chainId, String contract) {
    Boolean result = jdbc.queryForObject(
      """
        SELECT halted_reason IS NOT NULL
        FROM burn_scan_cursor
        WHERE chain_id = ?
          AND contract_address = ?
        """, Boolean.class, chainId, lower(contract)
    );
    return Boolean.TRUE.equals(result);
  }

  public void halt(long chainId, String contract, String reason) {

    jdbc.update(
      """
        UPDATE burn_scan_cursor
        SET halted_reason = ?,
            updated_at = now()
        WHERE chain_id = ?
          AND contract_address = ?
        """, reason, chainId, lower(contract)
    );
  }

  private record Authorization(
    long id, String bankDestinationToken
  ) {}

  private static String lower(String value) {
    return value.toLowerCase(Locale.ROOT);
  }

  public boolean release(CursorClaim claim) {

    return jdbc.update(
      """
        UPDATE burn_scan_cursor
        SET claimed_by = NULL,
            lease_expires_at = NULL,
            updated_at = now()
        WHERE chain_id = ?
          AND contract_address = ?
          AND claimed_by = ?
          AND lease_token = ?
          AND lease_expires_at > now()
        """,
      claim.chainId(),
      claim.contract(),
      claim.worker(),
      claim.token()
    ) == 1;
  }

  public String storedBlockHash(
    long chainId,
    String contract,
    long blockNumber) {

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
