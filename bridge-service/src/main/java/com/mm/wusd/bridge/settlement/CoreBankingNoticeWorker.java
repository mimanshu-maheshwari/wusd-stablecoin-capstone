package com.mm.wusd.bridge.settlement;

import java.time.Duration;
import java.util.UUID;

import org.springframework.stereotype.Service;

@Service
public class CoreBankingNoticeWorker {

  private final CoreBankingNoticeRepository repository;
  private final CoreBankingSettlementClient client;
  private final String workerId = "bank-notifier-" + UUID.randomUUID();

  public CoreBankingNoticeWorker(CoreBankingNoticeRepository repository, CoreBankingSettlementClient client) {
    this.repository = repository;
    this.client = client;
  }

  public int runOnce() {
    return runOnce(10, Duration.ofSeconds(30));
  }

  public int runOnce(int batchSize, Duration lease) {
    var claims = repository.claim(workerId, batchSize, lease);
    int acknowledged = 0;

    for (SettlementNotice notice : claims) {
      try {
        client.acknowledge(notice);

        if (repository.markAcknowledged(notice)) {
          acknowledged++;
        }
      } catch (RuntimeException exception) {
        repository.scheduleRetry(notice,
            exception.getMessage() == null ? "Unknown acknowledgment failure" : exception.getMessage());
      }
    }

    return acknowledged;
  }
}
