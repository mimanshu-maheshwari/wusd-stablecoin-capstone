package com.mm.wusd.bridge.incident;

import static com.mm.wusd.bridge.incident.IncidentModel.*;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public final class IncidentHashing {

  public static final String GENESIS_HASH = "0".repeat(64);

  private IncidentHashing() {
  }

  public static String digest(String... fields) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");

      for (String field : fields) {

        Objects.requireNonNull(field);

        byte[] bytes = field.getBytes(StandardCharsets.UTF_8);

        byte[] length = ByteBuffer.allocate(Integer.BYTES)
            .putInt(bytes.length)
            .array();

        digest.update(length);
        digest.update(bytes);
      }

      return HexFormat.of().formatHex(digest.digest());

    } catch (NoSuchAlgorithmException exception) {

      throw new IllegalStateException(
          "SHA-256 unavailable",
          exception);
    }
  }

  public static String evidenceHash(
      UUID incidentId,
      EvidenceType type,
      String reference,
      String content) {

    return digest(
        "WUSD-INCIDENT-EVIDENCE-V1",
        incidentId.toString(),
        type.name(),
        reference,
        content);
  }

  public static String proposalHash(
      UUID incidentId,
      UUID proposalId,
      Action action,
      String payload,
      String justification,
      String maker) {

    return digest(
        "WUSD-REMEDIATION-PROPOSAL-V1",
        incidentId.toString(),
        proposalId.toString(),
        action.name(),
        payload,
        justification,
        maker);
  }

  public static String eventHash(
      UUID incidentId,
      long sequence,
      String type,
      String actor,
      String data,
      String previousHash,
      Instant occurredAt) {

    return digest(
        "WUSD-INCIDENT-HISTORY-V1",
        incidentId.toString(),
        Long.toString(sequence),
        type,
        actor,
        data,
        previousHash,
        occurredAt.toString());
  }

  public static boolean verifyHistory(
      UUID incidentId,
      List<HistoryEvent> events) {

    String previous = GENESIS_HASH;

    long expectedSequence = 1;

    for (HistoryEvent event : events) {

      if (!incidentId.equals(
          event.incidentId())) {

        return false;
      }

      if (event.sequenceNo() != expectedSequence) {

        return false;
      }

      if (!previous.equals(
          event.previousHash())) {

        return false;
      }

      String calculated = eventHash(
          event.incidentId(),
          event.sequenceNo(),
          event.eventType(),
          event.actor(),
          event.eventData(),
          event.previousHash(),
          event.occurredAt());

      if (!calculated.equals(
          event.eventHash())) {

        return false;
      }

      previous = event.eventHash();

      expectedSequence++;
    }

    return !events.isEmpty();
  }
}
