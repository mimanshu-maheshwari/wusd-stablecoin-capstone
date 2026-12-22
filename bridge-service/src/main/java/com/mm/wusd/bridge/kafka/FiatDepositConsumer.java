package com.mm.wusd.bridge.kafka;

import java.nio.charset.StandardCharsets;
import java.util.Set;

import com.mm.wusd.bridge.api.DepositRequest;
import com.mm.wusd.bridge.inbox.FiatDepositRecordProcessor;
import com.mm.wusd.telemetry.Trace;

import io.opentelemetry.api.trace.SpanKind;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import tools.jackson.databind.json.JsonMapper;

@Component
public class FiatDepositConsumer {

  private final FiatDepositRecordProcessor processor;
  private final JsonMapper jsonMapper;
  private final Validator validator;

  public FiatDepositConsumer(FiatDepositRecordProcessor processor, JsonMapper jsonMapper, Validator validator) {
    this.processor = processor;
    this.jsonMapper = jsonMapper;
    this.validator = validator;
  }

  @KafkaListener(topics = FiatDepositProducer.TOPIC)
  public void consume(ConsumerRecord<String, String> record, Acknowledgment acknowledgment) {
    var header = record.headers().lastHeader("traceparent");

    String parent = header == null || header.value() == null || header.value().length > 128
        ? null
        : new String(header.value(), StandardCharsets.US_ASCII);

    try (Trace trace = Trace.start("kafka.fiat_deposited.consume", SpanKind.CONSUMER, Trace.extract(parent))) {
      try {
        FiatDepositedEvent event = jsonMapper.readValue(record.value(), FiatDepositedEvent.class);

        if (!"FiatDeposited".equals(event.eventType())) {
          throw new IllegalArgumentException("Unexpected Kafka event type");
        }

        if (record.key() == null || !record.key().equals(event.depositId())) {
          throw new IllegalArgumentException("Kafka key and depositId do not match");
        }

        DepositRequest request = event.toDepositRequest();
        Set<ConstraintViolation<DepositRequest>> violations = validator.validate(request);

        if (!violations.isEmpty()) {
          throw new IllegalArgumentException("Invalid FiatDeposited payload");
        }

        processor.process(record, request);

        // The transactional processor must return before acknowledgment.
        acknowledgment.acknowledge();

        Trace.event("kafka.deposit.acknowledged");
      } catch (RuntimeException | Error failure) {
        trace.failed();
        throw failure;
      }
    }
  }
}
