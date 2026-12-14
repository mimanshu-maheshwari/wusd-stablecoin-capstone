package com.mm.wusd.bank;

import static com.mm.wusd.bank.BankModel.*;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@ConditionalOnProperty(prefix = "bank.outbox", name = "enabled", havingValue = "true")
public class BankOutboxPublisher {

  private static final Logger LOG = LoggerFactory.getLogger(BankOutboxPublisher.class);

  private final JdbcTemplate jdbc;

  private final TransactionTemplate transactions;

  private final KafkaTemplate<String, String> kafka;

  private final String topic;

  public BankOutboxPublisher(
      JdbcTemplate jdbc,
      PlatformTransactionManager manager,
      KafkaTemplate<String, String> kafka,

      @Value("${bank.outbox.topic}") String topic) {

    this.jdbc = jdbc;

    this.transactions = new TransactionTemplate(manager);

    this.kafka = kafka;

    this.topic = topic;
  }

  @Scheduled(fixedDelayString = "${bank.outbox.poll-delay-ms:500}")
  public void publishNext() {

    OutboxItem item = claim();

    if (item == null) {
      return;
    }

    try {

      kafka.send(
          topic,
          item.kafkaKey(),
          item.payload()).get(20, TimeUnit.SECONDS);

      int updated = jdbc.update(
          """
              UPDATE bank_deposit_outbox
              SET
                  published_at = clock_timestamp(),
                  lease_owner = NULL,
                  lease_until = NULL
              WHERE event_id = ?
                AND lease_owner = ?
                AND published_at IS NULL
              """,
          item.eventId(),
          item.leaseOwner());

      if (updated != 1) {

        LOG.warn(
            "Bank outbox lease lost for event {}",
            item.eventId());
      }

    } catch (InterruptedException exception) {

      Thread.currentThread().interrupt();

    } catch (Exception exception) {

      LOG.warn(
          "Bank event {} delivery uncertain: {}",
          item.eventId(),
          exception.getClass().getSimpleName());
    }
  }

  private OutboxItem claim() {

    return transactions.execute(status -> {

      UUID leaseOwner = UUID.randomUUID();

      List<OutboxItem> records = jdbc.query(
          """
              WITH candidate AS (
                  SELECT event_id
                  FROM bank_deposit_outbox
                  WHERE published_at IS NULL
                    AND (
                        lease_until IS NULL
                        OR lease_until < clock_timestamp()
                    )
                  ORDER BY created_at, event_id
                  FOR UPDATE SKIP LOCKED
                  LIMIT 1
              )
              UPDATE bank_deposit_outbox o
              SET
                  lease_owner = ?,
                  lease_until =
                      clock_timestamp()
                      + INTERVAL '60 seconds',
                  attempts = attempts + 1
              FROM candidate c
              WHERE o.event_id = c.event_id
              RETURNING
                  o.event_id,
                  o.kafka_key,
                  o.payload,
                  o.lease_owner
              """,
          (rs, row) -> new OutboxItem(
              rs.getObject(
                  "event_id",
                  UUID.class),
              rs.getString("kafka_key"),
              rs.getString("payload"),
              rs.getObject(
                  "lease_owner",
                  UUID.class)),
          leaseOwner);

      return records.isEmpty()
          ? null
          : records.getFirst();
    });
  }
}
