package com.mm.wusd.bridge.concurrency;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "wusd.concurrency", name = "enabled", havingValue = "true", matchIfMissing = false)
public class ConcurrencyConfiguration {

  @Bean
  WorkloadLimits workloadLimits(
      @Value("${wusd.concurrency.mint:16}") int mint,
      @Value("${wusd.concurrency.burn:4}") int burn,
      @Value("${wusd.concurrency.payout:8}") int payout,
      @Value("${wusd.concurrency.audit:2}") int audit,
      @Value("${wusd.concurrency.shutdown-seconds:30}") long shutdownSeconds) {

    return new WorkloadLimits(
        mint,
        burn,
        payout,
        audit,
        Duration.ofSeconds(shutdownSeconds));
  }

  @Bean(destroyMethod = "close")
  WorkloadExecutors workloadExecutors(WorkloadLimits limits) {
    return new WorkloadExecutors(limits);
  }
}
