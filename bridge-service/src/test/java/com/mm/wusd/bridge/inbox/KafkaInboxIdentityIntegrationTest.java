package com.mm.wusd.bridge.inbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.mm.wusd.bridge.api.DepositRequest;
import com.mm.wusd.bridge.inbox.KafkaInboxRepository.InboxIdentityConflictException;
import com.mm.wusd.bridge.support.PostgresIntegrationTest;

class KafkaInboxIdentityIntegrationTest extends PostgresIntegrationTest {

  private static final String WALLET = "0x1111111111111111111111111111111111111111";

  @Autowired
  FiatDepositRecordProcessor processor;

  @Autowired
  KafkaInboxRepository inbox;

  @BeforeEach
  void cleanInbox() {
    jdbc.update("DELETE FROM kafka_inbox");
  }

  @Test
  void exactTransportReplayRemainsIdempotent() {

    String id = "DEP-" + UUID.randomUUID();

    var record = record(id, 100L, "100.00");

    assertTrue(processor.process(record, request(id, "100.00")).newDeposit());

    var replay = processor.process(record, request(id, "100.00"));

    assertFalse(replay.newInboxRecord());
    assertFalse(replay.newDeposit());
    assertEquals(1, inbox.countByRecord("fiat.deposited.v1", 3, 100L));
  }

  @Test
  void sameOffsetWithDifferentFinancialIdentityIsRejected() {

    String first = "DEP-" + UUID.randomUUID();
    String second = "DEP-" + UUID.randomUUID();

    processor.process(record(first, 101L, "100.00"), request(first, "100.00"));

    assertThrows(InboxIdentityConflictException.class,
        () -> processor.process(record(second, 101L, "500.00"), request(second, "500.00")));

    assertEquals(1, inbox.countByDepositId(first));
    assertEquals(0, inbox.countByDepositId(second));

    assertEquals(0L,
        jdbc.queryForObject("SELECT count(*) FROM mint_operations WHERE deposit_id = ?", Long.class, second));
    assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM mint_outbox WHERE deposit_id = ?", Long.class, second));
  }

  @Test
  void sameOffsetWithDifferentPayloadIsRejected() {

    String id = "DEP-" + UUID.randomUUID();

    processor.process(record(id, 102L, "100.00"), request(id, "100.00"));

    assertThrows(InboxIdentityConflictException.class,
        () -> processor.process(record(id, 102L, "200.00"), request(id, "200.00")));

    assertEquals(new BigDecimal("100000000"), jdbc.queryForObject("""
        SELECT amount_units FROM mint_operations WHERE deposit_id = ?
        """, BigDecimal.class, id));
  }

  @Test
  void differentOffsetWithSameFinancialIdentityRemainsIdempotent() {

    String id = "DEP-" + UUID.randomUUID();

    processor.process(record(id, 103L, "100.00"), request(id, "100.00"));

    var duplicate = processor.process(record(id, 104L, "100.00"), request(id, "100.00"));

    assertTrue(duplicate.newInboxRecord());
    assertFalse(duplicate.newDeposit());

    assertEquals(2, inbox.countByDepositId(id));

    assertEquals(1L, jdbc.queryForObject("""
        SELECT count(*) FROM mint_outbox WHERE deposit_id = ?
        """, Long.class, id));
  }

  private DepositRequest request(String id, String amount) {

    return new DepositRequest(id, "USER-42", WALLET, new BigDecimal(amount), "USD");
  }

  private ConsumerRecord<String, String> record(String id, long offset, String amount) {

    String payload = """
        {
            "eventType":"FiatDeposited",
            "depositId":"%s",
            "userId":"USER-42",
            "walletAddress":"%s",
            "amount":%s,
            "currency":"USD"
        }
        """.formatted(id, WALLET, amount);

    return new ConsumerRecord<>("fiat.deposited.v1", 3, offset, id, payload);
  }
}
