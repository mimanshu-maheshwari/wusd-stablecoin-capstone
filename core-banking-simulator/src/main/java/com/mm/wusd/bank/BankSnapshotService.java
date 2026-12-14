package com.mm.wusd.bank;

import static com.mm.wusd.bank.BankModel.*;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class BankSnapshotService {

  private final JdbcTemplate jdbc;

  private final TransactionTemplate transactions;

  private final int pageSize;

  public BankSnapshotService(
      JdbcTemplate jdbc,
      PlatformTransactionManager manager,

      @Value("${bank.snapshot.page-size:100}") int pageSize) {

    if (pageSize < 1 || pageSize > 1000) {

      throw new IllegalArgumentException(
          "Invalid snapshot page size");
    }

    this.jdbc = jdbc;

    this.transactions = new TransactionTemplate(manager);

    this.pageSize = pageSize;
  }

  public SnapshotPage snapshot(
      Instant asOf,
      String cursor) {

    if (asOf == null) {

      throw BankErrors.badRequest(
          "Audit cutoff is required");
    }

    Instant cutoff = asOf.truncatedTo(ChronoUnit.MICROS);

    if (!asOf.equals(cutoff)) {

      throw BankErrors.badRequest(
          "Cutoff must use microsecond precision or less");
    }

    if (cursor == null || cursor.isBlank()) {

      UUID snapshotId = createSnapshot(cutoff);

      return readPage(
          snapshotId,
          cutoff,
          0);
    }

    Cursor parsed = parseCursor(cursor);

    return readPage(
        parsed.snapshotId(),
        cutoff,
        parsed.position());
  }

  private UUID createSnapshot(Instant cutoff) {

    return Objects.requireNonNull(
        transactions.execute(status -> {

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

          Instant bankNow = jdbc.queryForObject(
              "SELECT clock_timestamp()",
              (rs, row) -> rs.getObject(
                  1,
                  OffsetDateTime.class).toInstant());

          if (cutoff.isAfter(bankNow)) {

            throw BankErrors.badRequest(
                "Audit cutoff is in the future");
          }

          OffsetDateTime sqlCutoff = cutoff.atOffset(
              ZoneOffset.UTC);

          jdbc.update(
              """
                  UPDATE bank_ledger_clock
                  SET closed_through = GREATEST(
                      closed_through,
                      ?
                  )
                  WHERE singleton_id = 1
                  """,
              sqlCutoff);

          long count = Objects.requireNonNull(
              jdbc.queryForObject(
                  """
                      SELECT count(*)
                      FROM bank_ledger_entry
                      WHERE posted_at <= ?
                      """,
                  Long.class,
                  sqlCutoff));

          UUID snapshotId = UUID.randomUUID();

          jdbc.update(
              """
                  INSERT INTO bank_audit_snapshot (
                      snapshot_id,
                      cutoff_at,
                      closed_through,
                      total_entries
                  )
                  VALUES (?, ?, ?, ?)
                  """,
              snapshotId,
              sqlCutoff,
              sqlCutoff,
              count);

          jdbc.update(
              """
                  INSERT INTO
                      bank_audit_snapshot_entry (
                          snapshot_id,
                          position,
                          ledger_entry_id
                      )
                  SELECT
                      ?,
                      row_number() OVER (
                          ORDER BY
                              posted_at,
                              sequence_id
                      ),
                      ledger_entry_id
                  FROM bank_ledger_entry
                  WHERE posted_at <= ?
                  """,
              snapshotId,
              sqlCutoff);

          return snapshotId;
        }));
  }

  private SnapshotPage readPage(
      UUID snapshotId,
      Instant expectedCutoff,
      long after) {

    List<Metadata> records = jdbc.query(
        """
            SELECT
                cutoff_at,
                closed_through,
                total_entries
            FROM bank_audit_snapshot
            WHERE snapshot_id = ?
            """,
        (rs, row) -> new Metadata(
            rs.getObject(
                "cutoff_at",
                OffsetDateTime.class).toInstant(),
            rs.getObject(
                "closed_through",
                OffsetDateTime.class).toInstant(),
            rs.getLong("total_entries")),
        snapshotId);

    if (records.isEmpty()) {

      throw BankErrors.notFound(
          "Snapshot does not exist");
    }

    Metadata metadata = records.getFirst();

    if (!metadata.cutoff().equals(expectedCutoff)) {

      throw BankErrors.badRequest(
          "Cursor cutoff does not match snapshot");
    }

    if (after < 0 || after > metadata.total()) {

      throw BankErrors.badRequest(
          "Invalid cursor position");
    }

    List<AuditEntry> entries = jdbc.query(
        """
            SELECT
                l.ledger_entry_id,
                l.flow,
                l.event_key,
                l.wallet,
                l.payout_reference,
                l.amount_units,
                l.posting_kind,
                l.currency,
                l.posted_at
            FROM bank_audit_snapshot_entry s
            JOIN bank_ledger_entry l
              ON l.ledger_entry_id =
                 s.ledger_entry_id
            WHERE s.snapshot_id = ?
              AND s.position > ?
            ORDER BY s.position
            LIMIT ?
            """,
        (rs, row) -> new AuditEntry(
            rs.getObject(
                "ledger_entry_id",
                UUID.class).toString(),
            rs.getString("flow"),
            rs.getString("event_key"),
            rs.getString("wallet"),
            rs.getString("payout_reference"),
            rs.getBigDecimal("amount_units")
                .toBigIntegerExact()
                .toString(),
            rs.getString("posting_kind"),
            rs.getString("currency"),
            rs.getObject(
                "posted_at",
                OffsetDateTime.class).toInstant()),
        snapshotId,
        after,
        pageSize);

    long next = after + entries.size();

    if (entries.isEmpty()
        && after < metadata.total()) {

      throw new IllegalStateException(
          "Snapshot membership is incomplete");
    }

    String nextCursor = next < metadata.total()
        ? snapshotId + ":" + next
        : null;

    return new SnapshotPage(
        snapshotId.toString(),
        metadata.closedThrough(),
        metadata.total(),
        nextCursor,
        List.copyOf(entries));
  }

  private Cursor parseCursor(String value) {

    try {

      String[] parts = value.split(":", -1);

      if (parts.length != 2) {

        throw new IllegalArgumentException(
            "Invalid cursor format");
      }

      return new Cursor(
          UUID.fromString(parts[0]),
          Long.parseLong(parts[1]));

    } catch (IllegalArgumentException exception) {

      throw BankErrors.badRequest(
          "Invalid audit cursor");
    }
  }

  private record Cursor(
      UUID snapshotId,
      long position) {
  }

  private record Metadata(
      Instant cutoff,
      Instant closedThrough,
      long total) {
  }
}
