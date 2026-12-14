package com.mm.wusd.bank;

import static com.mm.wusd.bank.BankModel.*;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
// import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.json.JsonMapper;

@Service
public class BankLedgerService {

  private final JdbcTemplate jdbc;

  private final TransactionTemplate transactions;

  private final JsonMapper jsonMapper;

  private final long chainId;

  private final String contractAddress;

  public BankLedgerService(
      JdbcTemplate jdbc,
      PlatformTransactionManager manager,

      @Value("${bank.deployment.chain-id}") long chainId,

      @Value("${bank.deployment.contract-address}") String contractAddress) {
    this.jdbc = jdbc;

    this.transactions = new TransactionTemplate(manager);

    this.jsonMapper = JsonMapper.builder().build();

    this.chainId = chainId;

    this.contractAddress = BankEventKeys.wallet(contractAddress);

    if (chainId <= 0) {
      throw new IllegalArgumentException(
          "Invalid chain ID");
    }
  }

  public DepositResponse deposit(
      DepositRequest request) {

    String depositId = BankEventKeys.identifier(
        request.depositId());

    String userId = BankEventKeys.identifier(
        request.userId());

    String wallet = BankEventKeys.wallet(
        request.walletAddress());

    BigInteger amount = BankEventKeys.units(
        request.amount());

    if (!"USD".equals(request.currency())) {

      throw BankErrors.badRequest(
          "Only USD deposits are supported");
    }

    String key = BankEventKeys.depositKey(depositId);

    String operationId = "deposit:" + depositId;

    return Objects.requireNonNull(
        transactions.execute(status -> {

          lockLedgerClock();

          LedgerEntry existing = find(operationId);

          if (existing != null) {

            verifyDeposit(
                existing,
                userId,
                wallet,
                amount,
                key);

            return depositResponse(
                depositId,
                existing);
          }

          UUID receipt = UUID.randomUUID();

          LedgerEntry entry = new LedgerEntry(
              receipt,
              operationId,
              Flow.MINT,
              key,
              userId,
              wallet,
              null,
              amount,
              "MINT_BACKING_CREDIT",
              "USD",
              postingTime());

          insertLedgerEntry(entry);

          insertJournal(entry);

          jdbc.update(
              """
                  UPDATE bank_backing_balance
                  SET amount_units =
                      amount_units + ?
                  WHERE singleton_id = 1
                  """,
              new BigDecimal(amount));

          createDepositOutbox(
              depositId,
              entry);

          return depositResponse(
              depositId,
              entry);
        }));
  }

  public void authorizePayout(
      PayoutAuthorizationRequest request) {

    String burnId = BankEventKeys.bytes32(
        request.burnId());

    String reference = BankEventKeys.bytes32(
        request.payoutReference());

    String wallet = BankEventKeys.wallet(
        request.wallet());

    BigInteger amount = BankEventKeys.positive(
        request.amountUnits());

    transactions.executeWithoutResult(status -> {

      lockLedgerClock();

      Authorization existing = findAuthorization(burnId);

      if (existing != null) {

        verifyAuthorization(
            existing,
            reference,
            wallet,
            amount);

        return;
      }

      Long used = jdbc.queryForObject(
          """
              SELECT count(*)
              FROM bank_payout_authorization
              WHERE payout_reference = ?
              """,
          Long.class,
          reference);

      if (used != null && used > 0) {

        throw BankErrors.conflict(
            "Payout reference already authorized");
      }

      jdbc.update(
          """
              INSERT INTO bank_payout_authorization (
                  burn_id,
                  payout_reference,
                  wallet,
                  amount_units
              )
              VALUES (?, ?, ?, ?)
              """,
          burnId,
          reference,
          wallet,
          new BigDecimal(amount));
    });
  }

  public PayoutResponse payout(
      String payoutId,
      String idempotencyKey,
      PayoutRequest request) {

    String burnId = BankEventKeys.bytes32(
        request.burnId());

    String reference = BankEventKeys.bytes32(
        request.payoutReference());

    String wallet = BankEventKeys.wallet(
        request.wallet());

    BigInteger amount = BankEventKeys.positive(
        request.amountUnits());

    String expectedId = "wusd-burn:"
        + chainId
        + ":"
        + contractAddress
        + ":"
        + burnId;

    if (!expectedId.equals(payoutId)
        || !expectedId.equals(idempotencyKey)) {

      throw BankErrors.badRequest(
          "Invalid payout identity");
    }

    String operationId = "payout:" + payoutId;

    return Objects.requireNonNull(
        transactions.execute(status -> {

          lockLedgerClock();

          LedgerEntry existing = find(operationId);

          if (existing != null) {

            if (existing.flow() != Flow.BURN
                || !existing.eventKey()
                    .equals(burnId)
                || !existing.wallet()
                    .equals(wallet)
                || !existing.amountUnits()
                    .equals(amount)
                || !Objects.equals(
                    existing.payoutReference(),
                    reference)) {

              throw BankErrors.conflict(
                  "Conflicting payout retry");
            }

            return payoutResponse(
                payoutId,
                existing);
          }

          Authorization authorization = findAuthorization(burnId);

          if (authorization == null) {

            throw BankErrors.forbidden(
                "Payout is not authorized");
          }

          verifyAuthorization(
              authorization,
              reference,
              wallet,
              amount);

          int updated = jdbc.update(
              """
                  UPDATE bank_backing_balance
                  SET amount_units =
                      amount_units - ?
                  WHERE singleton_id = 1
                    AND amount_units >= ?
                  """,
              new BigDecimal(amount),
              new BigDecimal(amount));

          if (updated != 1) {

            throw BankErrors.conflict(
                "Insufficient fiat backing");
          }

          LedgerEntry entry = new LedgerEntry(
              UUID.randomUUID(),
              operationId,
              Flow.BURN,
              burnId,
              null,
              wallet,
              reference,
              amount,
              "BURN_PAYOUT_DEBIT",
              "USD",
              postingTime());

          insertLedgerEntry(entry);

          insertJournal(entry);

          return payoutResponse(
              payoutId,
              entry);
        }));
  }

  private void lockLedgerClock() {

    jdbc.queryForObject(
        """
            SELECT closed_through
            FROM bank_ledger_clock
            WHERE singleton_id = 1
            FOR UPDATE
            """,
        (rs, row) -> rs.getObject(
            1,
            OffsetDateTime.class));
  }

  private Instant postingTime() {

    return Objects.requireNonNull(
        jdbc.queryForObject(
            """
                SELECT GREATEST(
                    clock_timestamp(),
                    closed_through
                        + INTERVAL '1 microsecond'
                )
                FROM bank_ledger_clock
                WHERE singleton_id = 1
                """,
            (rs, row) -> rs.getObject(
                1,
                OffsetDateTime.class).toInstant()));
  }

  private LedgerEntry find(String operationId) {

    List<LedgerEntry> entries = jdbc.query(
        """
            SELECT *
            FROM bank_ledger_entry
            WHERE operation_id = ?
            """,
        (rs, row) -> readLedgerEntry(rs),
        operationId);

    return entries.isEmpty()
        ? null
        : entries.getFirst();
  }

  private LedgerEntry readLedgerEntry(
      ResultSet rs) throws SQLException {

    return new LedgerEntry(
        rs.getObject(
            "ledger_entry_id",
            UUID.class),
        rs.getString("operation_id"),
        Flow.valueOf(rs.getString("flow")),
        rs.getString("event_key"),
        rs.getString("user_id"),
        rs.getString("wallet"),
        rs.getString("payout_reference"),
        rs.getBigDecimal("amount_units")
            .toBigIntegerExact(),
        rs.getString("posting_kind"),
        rs.getString("currency"),
        rs.getObject(
            "posted_at",
            OffsetDateTime.class).toInstant());
  }

  private void insertLedgerEntry(
      LedgerEntry entry) {

    jdbc.update(
        """
            INSERT INTO bank_ledger_entry (
                ledger_entry_id,
                operation_id,
                flow,
                event_key,
                user_id,
                wallet,
                payout_reference,
                amount_units,
                currency,
                posting_kind,
                posted_at
            )
            VALUES (
                ?, ?, ?, ?, ?, ?,
                ?, ?, ?, ?, ?
            )
            """,
        entry.ledgerEntryId(),
        entry.operationId(),
        entry.flow().name(),
        entry.eventKey(),
        entry.userId(),
        entry.wallet(),
        entry.payoutReference(),
        new BigDecimal(entry.amountUnits()),
        entry.currency(),
        entry.postingKind(),
        entry.postedAt()
            .atOffset(ZoneOffset.UTC));
  }

  private void insertJournal(
      LedgerEntry entry) {

    boolean mint = entry.flow() == Flow.MINT;

    String debit = mint
        ? "SETTLEMENT_CASH"
        : "WUSD_BACKING_LIABILITY";

    String credit = mint
        ? "WUSD_BACKING_LIABILITY"
        : "SETTLEMENT_CASH";

    jdbc.update(
        """
            INSERT INTO bank_journal (
                ledger_entry_id,
                debit_account,
                credit_account,
                amount_units
            )
            VALUES (?, ?, ?, ?)
            """,
        entry.ledgerEntryId(),
        debit,
        credit,
        new BigDecimal(entry.amountUnits()));
  }

  private void createDepositOutbox(
      String depositId,
      LedgerEntry entry) {

    var event = jsonMapper.createObjectNode();

    event.put(
        "depositId",
        depositId);

    event.put(
        "userId",
        entry.userId());

    event.put(
        "walletAddress",
        entry.wallet());

    event.put(
        "amount",
        new BigDecimal(
            entry.amountUnits(),
            6));

    event.put("currency", "USD");

    jdbc.update(
        """
            INSERT INTO bank_deposit_outbox (
                event_id,
                kafka_key,
                payload
            )
            VALUES (?, ?, ?)
            """,
        entry.ledgerEntryId(),
        depositId,
        event.toString());
  }

  private Authorization findAuthorization(
      String burnId) {

    List<Authorization> records = jdbc.query(
        """
            SELECT
                payout_reference,
                wallet,
                amount_units
            FROM bank_payout_authorization
            WHERE burn_id = ?
            """,
        (rs, row) -> new Authorization(
            rs.getString("payout_reference"),
            rs.getString("wallet"),
            rs.getBigDecimal("amount_units")
                .toBigIntegerExact()),
        burnId);

    return records.isEmpty()
        ? null
        : records.getFirst();
  }

  private void verifyAuthorization(
      Authorization existing,
      String reference,
      String wallet,
      BigInteger amount) {

    if (!existing.reference().equals(reference)
        || !existing.wallet().equals(wallet)
        || !existing.amount().equals(amount)) {

      throw BankErrors.conflict(
          "Payout does not match authorization");
    }
  }

  private void verifyDeposit(
      LedgerEntry existing,
      String userId,
      String wallet,
      BigInteger amount,
      String eventKey) {

    if (existing.flow() != Flow.MINT
        || !Objects.equals(
            existing.userId(),
            userId)
        || !existing.wallet().equals(wallet)
        || !existing.amountUnits().equals(amount)
        || !existing.eventKey().equals(eventKey)) {

      throw BankErrors.conflict(
          "Conflicting deposit retry");
    }
  }

  private DepositResponse depositResponse(
      String depositId,
      LedgerEntry entry) {

    return new DepositResponse(
        depositId,
        "POSTED",
        entry.eventKey(),
        entry.amountUnits().toString(),
        entry.ledgerEntryId());
  }

  private PayoutResponse payoutResponse(
      String payoutId,
      LedgerEntry entry) {

    return new PayoutResponse(
        payoutId,
        "SETTLED",
        entry.amountUnits().toString(),
        entry.ledgerEntryId());
  }

  private record Authorization(
      String reference,
      String wallet,
      BigInteger amount) {
  }
}
