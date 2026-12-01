package com.mm.wusd.bridge.settlement;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(
  prefix = "wusd.core-banking.notifier",
  name = "enabled",
  havingValue = "true"
)
public class CoreBankingNoticeScheduler {

  private final CoreBankingNoticeWorker worker;

  public CoreBankingNoticeScheduler(
    CoreBankingNoticeWorker worker
  ) {
    this.worker = worker;
  }

  @Scheduled(
    fixedDelayString =
      "${wusd.core-banking.notifier.poll-ms:1000}"
  )
  public void poll() {
    worker.runOnce();
  }
}

