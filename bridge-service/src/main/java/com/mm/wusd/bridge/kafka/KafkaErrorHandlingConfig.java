package com.mm.wusd.bridge.kafka;

import java.time.Duration;

import com.mm.wusd.bridge.exception.DepositConflictException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

@Configuration
public class KafkaErrorHandlingConfig {

  private static final Logger LOG = LoggerFactory.getLogger(KafkaErrorHandlingConfig.class);

  @Bean
  public DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> kafkaTemplate) {
    DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(kafkaTemplate);

    recoverer.setFailIfSendResultIsError(true);
    recoverer.setWaitForSendResultTimeout(Duration.ofSeconds(15));

    DefaultErrorHandler handler = new DefaultErrorHandler(recoverer, new FixedBackOff(1000L, 2L));

    handler.setRetryListeners((record, exception, deliveryAttempt) -> {
      LOG.warn("Kafka processing failed: attempt={} exceptionType={}", deliveryAttempt,
          exception.getClass().getSimpleName());
    });

    handler.addNotRetryableExceptions(IllegalArgumentException.class, DepositConflictException.class);
    handler.setCommitRecovered(true);

    return handler;
  }
}
