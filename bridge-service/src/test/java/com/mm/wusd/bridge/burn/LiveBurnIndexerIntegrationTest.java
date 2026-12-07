package com.mm.wusd.bridge.burn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.fail;

@EnabledIfEnvironmentVariable(named = "WUSD_RUN_LIVE_BURN_TEST", matches = "true")
@SpringBootTest(
  properties = {
    "spring.datasource.url=${DB_URL:jdbc:postgresql://localhost:5432/wusd}",
    "spring.datasource.username=${DB_USER:wusd}",
    "spring.datasource.password=${DB_PASSWORD:wusd_dev_password}",
    "wusd.besu.rpc-url=${WUSD_BESU_RPC_URL:http://localhost:8545}",
    "spring.kafka.listener.auto-startup=false",
    "spring.kafka.admin.auto-create=false",
    "wusd.outbox.worker.enabled=false",
    "wusd.core-banking.notifier.enabled=false",
    "wusd.burn.indexer.enabled=false",
    "wusd.burn.payout.enabled=false"
  }
)
class LiveBurnIndexerIntegrationTest {

  @Autowired
  BurnRepository repository;

  @Autowired
  BurnBlockIndexer indexer;

  @Autowired
  JdbcTemplate jdbc;

  @Test
  void indexesDevelopmentBurn() {

    long chainId = Long.parseLong(System.getenv("WUSD_BURN_CHAIN_ID"));

    String contract = System.getenv("WUSD_BURN_CONTRACT").toLowerCase(Locale.ROOT);

    long deploymentBlock = Long.parseLong(
      System.getenv("WUSD_BURN_DEPLOYMENT_BLOCK"));

    repository.initialize(chainId, contract, deploymentBlock);

    for (int i = 0; i < 250; i++) {

      String result = indexer.scanOne(chainId, contract, "live-burn-test", 3);

      if ("BLOCK_COMMITTED".equals(result)) {
        continue;
      }

      if ("WAIT_FOR_CHAIN".equals(result)
          || "NO_AVAILABLE_CURSOR".equals(result)) {
        break;
      }

      fail("Indexer stopped: " + result);
    }

    assertFalse(repository.halted(chainId, contract));

    Boolean burnIndexed = jdbc.queryForObject(
      """
        SELECT EXISTS (
          SELECT 1 FROM burn_event_inbox
          WHERE chain_id = ? AND contract_address = ? AND block_number >= ?
        )
        """, Boolean.class, chainId, contract, deploymentBlock
    );
    assertEquals(Boolean.TRUE, burnIndexed,
      "Expected an indexed burn for the configured chain and contract");
  }
}
