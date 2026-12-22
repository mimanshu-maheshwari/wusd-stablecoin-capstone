package com.mm.wusd.bank;

import java.math.BigInteger;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/mint-settlements")
public class BankMintNoticeController {

  private final BankAuthentication authentication;
  private final JdbcTemplate jdbc;
  private final long chainId;
  private final String contract;

  public BankMintNoticeController(BankAuthentication authentication, JdbcTemplate jdbc,
      @Value("${bank.deployment.chain-id}") long chainId,
      @Value("${bank.deployment.contract-address}") String contract) {
    this.authentication = authentication;
    this.jdbc = jdbc;
    this.chainId = chainId;
    this.contract = BankEventKeys.wallet(contract);
  }

  public record Notice(String depositId, long chainId, String transactionHash, String contractAddress,
      String depositKey, String recipient, BigInteger amountUnits) {
  }

  @PutMapping("/{depositId}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Transactional
  public void acknowledge(@PathVariable String depositId,
      @RequestHeader(value = "Authorization", required = false) String authorization,
      @RequestHeader("Idempotency-Key") String idempotencyKey,
      @RequestBody Notice notice) {

    authentication.requireOperation(authorization);

    String id = BankEventKeys.identifier(depositId);
    String hash = BankEventKeys.bytes32(notice.transactionHash());
    String key = BankEventKeys.bytes32(notice.depositKey());
    String recipient = BankEventKeys.wallet(notice.recipient());
    String address = BankEventKeys.wallet(notice.contractAddress());
    BigInteger amount = BankEventKeys.positive(notice.amountUnits());

    if (!id.equals(notice.depositId()) || !("wusd-mint:" + id).equals(idempotencyKey) || notice.chainId() != chainId
        || !contract.equals(address) || !BankEventKeys.depositKey(id).equals(key)) {
      throw BankErrors.badRequest("Invalid settlement identity");
    }

    Long matchingDeposit = jdbc.queryForObject("""
        SELECT count(*)
        FROM bank_ledger_entry
        WHERE operation_id = ? AND flow = 'MINT' AND event_key = ? AND wallet = ? AND amount_units = ?
        """, Long.class, "deposit:" + id, key, recipient, amount);

    if (matchingDeposit == null || matchingDeposit != 1) {
      throw BankErrors.conflict("Settlement does not match an authoritative bank deposit");
    }

    jdbc.update(
        """
            INSERT INTO bank_mint_settlement_notice
                (deposit_id, idempotency_key, chain_id, contract_address, transaction_hash, deposit_key, recipient, amount_units)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT DO NOTHING
            """,
        id, idempotencyKey, chainId, contract, hash, key, recipient, amount);

    Long matchingNotice = jdbc.queryForObject("""
        SELECT count(*)
        FROM bank_mint_settlement_notice
        WHERE deposit_id = ? AND idempotency_key = ? AND chain_id = ? AND contract_address = ?
          AND transaction_hash = ? AND deposit_key = ? AND recipient = ? AND amount_units = ?
        """, Long.class, id, idempotencyKey, chainId, contract, hash, key, recipient, amount);

    if (matchingNotice == null || matchingNotice != 1) {
      throw BankErrors.conflict("Conflicting mint settlement notice");
    }
  }
}
