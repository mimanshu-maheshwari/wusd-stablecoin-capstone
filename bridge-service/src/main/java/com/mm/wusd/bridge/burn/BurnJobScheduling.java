package com.mm.wusd.bridge.burn;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.UUID;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class BurnJobScheduling {

  @Configuration(proxyBeanMethods = false)
  @ConditionalOnProperty(
    prefix = "wusd.burn.indexer",
    name = "enabled",
    havingValue = "true"
  )
  public static class Indexer {

    private final BurnBlockIndexer indexer;
    private final String workerId = "burn-index-" + UUID.randomUUID();

    private final long chainId;
    private final String contract;
    private final int safetyDepth;

    public Indexer(
      BurnBlockIndexer indexer,
      @Value("${wusd.burn.chain-id}") long chainId,
      @Value("${wusd.burn.contract-address}") String contract,
      @Value("${wusd.burn.safety-depth:3}") int safetyDepth
    ) {

      this.indexer = indexer;
      this.chainId = chainId;
      this.contract = contract;
      this.safetyDepth = safetyDepth;
    }

    @Scheduled(fixedDelayString = "${wusd.burn.indexer.poll-ms:1500}")
    public void scan() {
      indexer.scanOne(chainId, contract, workerId, safetyDepth);
    }
  }

  @Configuration(proxyBeanMethods = false)
  @ConditionalOnProperty(
    prefix = "wusd.burn.payout",
    name = "enabled",
    havingValue = "true"
  )
  public static class Payouts {

    private final PayoutWorker worker;

    public Payouts(PayoutWorker worker) {this.worker = worker;}

    @Scheduled(fixedDelayString = "${wusd.burn.payout.poll-ms:2000}")
    public void poll() {worker.runOnce();}
  }
}
