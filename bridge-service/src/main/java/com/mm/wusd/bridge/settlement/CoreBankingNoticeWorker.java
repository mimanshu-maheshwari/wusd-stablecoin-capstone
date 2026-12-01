package com.mm.wusd.bridge.settlement;

import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

@Service
public class CoreBankingNoticeWorker {

  private final CoreBankingNoticeRepository repository;
  private final CoreBankingSettlementClient client;

  private final String workerId =
    "bank-notifier-" + UUID.randomUUID();

  public CoreBankingNoticeWorker(
    CoreBankingNoticeRepository repository,
    CoreBankingSettlementClient client
  ) {

    this.repository = repository;
    this.client = client;
  }

  public int runOnce() {

    List<SettlementNotice> claims =
      repository.claim(
        workerId,
        10,
        Duration.ofSeconds(30)
      );

    int acknowledged = 0;

    for (SettlementNotice notice : claims) {
      try {
        client.acknowledge(notice);

        if (repository.markAcknowledged(notice)) {
          acknowledged++;
        }

      } catch (RuntimeException ex) {

        repository.scheduleRetry(
          notice,
          ex.getMessage() == null
          ? "Unknown acknowledgment failure"
          : ex.getMessage()
        );
      }
    }

    return acknowledged;
  }
}

