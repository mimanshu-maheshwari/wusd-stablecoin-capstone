package com.mm.wusd.bridge.kafka;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonContainerStoppingErrorHandler;
import org.springframework.kafka.listener.CommonDelegatingErrorHandler;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.transaction.TransactionException;
import org.springframework.util.backoff.FixedBackOff;

import com.mm.wusd.bridge.exception.DepositConflictException;
import com.mm.wusd.bridge.inbox.KafkaInboxRepository.InboxIdentityConflictException;

/**
 * KafkaErrorHandlingConfig
 */
@Configuration
public class KafkaErrorHandlingConfig {

  private static final Logger LOG = LoggerFactory.getLogger(KafkaErrorHandlingConfig.class);

  @Bean
  public CommonErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> kafkaTemplate) {

    DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(kafkaTemplate);

    recoverer.setFailIfSendResultIsError(true);
    recoverer.setWaitForSendResultTimeout(Duration.ofSeconds(15));

    DefaultErrorHandler ordinaryHandler = new DefaultErrorHandler(recoverer, new FixedBackOff(1000L, 2L));

    ordinaryHandler.setRetryListeners((record, exception, deliveryAttempt) -> LOG.warn(
        "Kafka processing failed: attempt={} exceptionType={}", deliveryAttempt, exception.getClass().getSimpleName()));

    ordinaryHandler.addNotRetryableExceptions(IllegalArgumentException.class, DepositConflictException.class);
    ordinaryHandler.setCommitRecovered(true);

    CommonContainerStoppingErrorHandler stoppingHandler = new CommonContainerStoppingErrorHandler();

    Map<Class<? extends Throwable>, CommonErrorHandler> delegates = new LinkedHashMap<>();

    delegates.put(InboxIdentityConflictException.class, stoppingHandler);
    delegates.put(DataAccessException.class, stoppingHandler);
    delegates.put(TransactionException.class, stoppingHandler);

    CommonDelegatingErrorHandler handler = new CommonDelegatingErrorHandler(ordinaryHandler);

    handler.setCauseChainTraversing(true);
    handler.setErrorHandlers(delegates);

    return handler;
  }
}
