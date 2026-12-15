package com.mm.wusd.bridge.incident;

import static com.mm.wusd.bridge.incident.IncidentModel.*;
import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class IncidentHashingTest {

  @Test
  void hashingIsDeterministic() {

    assertEquals(
        IncidentHashing.digest("a", "b"),
        IncidentHashing.digest("a", "b"));
  }

  @Test
  void fieldBoundariesAreUnambiguous() {

    assertNotEquals(
        IncidentHashing.digest("AB", "C"),
        IncidentHashing.digest("A", "BC"));
  }

  @Test
  void modifiedProposalChangesHash() {

    UUID incident = UUID.randomUUID();

    UUID proposal = UUID.randomUUID();

    String original = IncidentHashing.proposalHash(
        incident,
        proposal,
        Action.BANK_COMPENSATION,
        "{\"amountUnits\":\"50000000\"}",
        "Correct excess credit",
        "maker");

    String modified = IncidentHashing.proposalHash(
        incident,
        proposal,
        Action.BANK_COMPENSATION,
        "{\"amountUnits\":\"5000000000\"}",
        "Correct excess credit",
        "maker");

    assertNotEquals(
        original,
        modified);
  }

  @Test
  void validHistoryCanBeVerified() {

    UUID incident = UUID.randomUUID();

    HistoryEvent first = event(
        incident,
        1,
        "OPENED",
        IncidentHashing.GENESIS_HASH);

    HistoryEvent second = event(
        incident,
        2,
        "APPROVED",
        first.eventHash());

    assertTrue(
        IncidentHashing.verifyHistory(
            incident,
            List.of(first, second)));
  }

  @Test
  void alteredEventIsDetected() {

    UUID incident = UUID.randomUUID();

    HistoryEvent original = event(
        incident,
        1,
        "OPENED",
        IncidentHashing.GENESIS_HASH);

    HistoryEvent altered = new HistoryEvent(
        original.incidentId(),
        original.sequenceNo(),
        "APPROVED",
        original.actor(),
        original.eventData(),
        original.previousHash(),
        original.eventHash(),
        original.occurredAt());

    assertFalse(
        IncidentHashing.verifyHistory(
            incident,
            List.of(altered)));
  }

  @Test
  void missingIntermediateEventIsDetected() {

    UUID incident = UUID.randomUUID();

    HistoryEvent first = event(
        incident,
        1,
        "OPENED",
        IncidentHashing.GENESIS_HASH);

    HistoryEvent second = event(
        incident,
        2,
        "PROPOSED",
        first.eventHash());

    HistoryEvent third = event(
        incident,
        3,
        "APPROVED",
        second.eventHash());

    assertFalse(
        IncidentHashing.verifyHistory(
            incident,
            List.of(first, third)));
  }

  private HistoryEvent event(
      UUID incident,
      long sequence,
      String eventType,
      String previous) {

    Instant timestamp = Instant.parse(
        "2026-12-15T00:00:00Z");

    String hash = IncidentHashing.eventHash(
        incident,
        sequence,
        eventType,
        "test-actor",
        "test-data",
        previous,
        timestamp);

    return new HistoryEvent(
        incident,
        sequence,
        eventType,
        "test-actor",
        "test-data",
        previous,
        hash,
        timestamp);
  }
}
