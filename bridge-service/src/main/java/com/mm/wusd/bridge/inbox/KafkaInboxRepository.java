package com.mm.wusd.bridge.inbox;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class KafkaInboxRepository {

  private final JdbcTemplate jdbc;

  public KafkaInboxRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public boolean insertIfAbsent(ConsumerRecord<String, String> record, String depositId) {

    Objects.requireNonNull(record);
    Objects.requireNonNull(depositId);
    Objects.requireNonNull(record.key());
    Objects.requireNonNull(record.value());

    String payloadHash = sha256(record.value());

    int affected = jdbc.update("""
        INSERT INTO kafka_inbox (
            topic_name, partition_number, record_offset, record_key, deposit_id, payload_sha256
        )
        VALUES (?, ?, ?, ?, ?, ?)
        ON CONFLICT (topic_name, partition_number, record_offset) DO NOTHING
        """, record.topic(), record.partition(), record.offset(), record.key(), depositId, payloadHash);

    if (affected == 1) {
      return true;
    }

    var existing = jdbc.query("""
        SELECT record_key, deposit_id, payload_sha256
        FROM kafka_inbox
        WHERE topic_name = ?
          AND partition_number = ?
          AND record_offset = ?
        """,
        (rs, row) -> new ExistingRecord(rs.getString("record_key"), rs.getString("deposit_id"),
            rs.getString("payload_sha256")),
        record.topic(), record.partition(), record.offset());

    if (existing.size() != 1) {
      throw new InboxIdentityConflictException();
    }

    ExistingRecord previous = existing.getFirst();

    if (!previous.recordKey().equals(record.key())
        || !previous.depositId().equals(depositId)
        || !previous.payloadHash().equals(payloadHash)) {

      throw new InboxIdentityConflictException();
    }

    return false;
  }

  public long countByDepositId(String depositId) {

    Long count = jdbc.queryForObject("""
        SELECT COUNT(*)
        FROM kafka_inbox
        WHERE deposit_id = ?
        """, Long.class, depositId);

    return count == null ? 0 : count;
  }

  public long countByRecord(String topic, int partition, long offset) {

    Long count = jdbc.queryForObject("""
        SELECT COUNT(*)
        FROM kafka_inbox
        WHERE topic_name = ?
          AND partition_number = ?
          AND record_offset = ?
        """, Long.class, topic, partition, offset);

    return count == null ? 0 : count;
  }

  private static String sha256(String value) {

    try {
      byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));

      return HexFormat.of().formatHex(digest);

    } catch (NoSuchAlgorithmException exception) {

      throw new IllegalStateException("SHA-256 unavailable", exception);
    }
  }

  private record ExistingRecord(String recordKey, String depositId, String payloadHash) {
  }

  public static final class InboxIdentityConflictException extends IllegalStateException {

    public InboxIdentityConflictException() {
      super("Kafka transport identity conflicts with previously committed evidence");
    }
  }
}
