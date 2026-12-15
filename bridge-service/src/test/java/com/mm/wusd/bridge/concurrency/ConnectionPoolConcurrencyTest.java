package com.mm.wusd.bridge.concurrency;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

class ConnectionPoolConcurrencyTest {

  private static final GenericContainer<?> POSTGRES = new GenericContainer<>(
      "postgres:17-alpine")
      .withEnv(
          "POSTGRES_DB",
          "concurrency_lab")
      .withEnv(
          "POSTGRES_USER",
          "lab")
      .withEnv(
          "POSTGRES_PASSWORD",
          "lab-password")
      .withExposedPorts(5432)
      .waitingFor(
          Wait.forLogMessage(
              """
                  .*database system is ready to accept connections.*\\s
                  """.strip(),
              2));

  private static HikariDataSource datasource;

  private static JdbcTemplate jdbc;

  private static TransactionTemplate transactions;

  @BeforeAll
  static void startDatabase() {

    POSTGRES.start();

    HikariConfig config = new HikariConfig();

    config.setJdbcUrl(
        "jdbc:postgresql://"
            + POSTGRES.getHost()
            + ":"
            + POSTGRES.getMappedPort(5432)
            + "/concurrency_lab");

    config.setUsername("lab");

    config.setPassword("lab-password");

    config.setMaximumPoolSize(2);

    config.setMinimumIdle(0);

    config.setConnectionTimeout(1000);

    config.setPoolName(
        "ConcurrencyLabPool");

    datasource = new HikariDataSource(config);

    jdbc = new JdbcTemplate(datasource);

    transactions = new TransactionTemplate(
        new DataSourceTransactionManager(
            datasource));

    jdbc.execute(
        """
            CREATE TABLE execution_probe (
                id BIGINT PRIMARY KEY,
                status VARCHAR(30) NOT NULL
            )
            """);
  }

  @AfterAll
  static void stopDatabase() {

    if (datasource != null) {

      datasource.close();
    }

    POSTGRES.stop();
  }

  @Test
  void blockingInsideTransactionsExhaustsPool()
      throws Exception {

    CountDownLatch occupied = new CountDownLatch(2);

    CountDownLatch release = new CountDownLatch(1);

    try (var executor = new BoundedExecutor(
        "bad-transaction",
        2,
        Duration.ofSeconds(5))) {

      try {

        for (int i = 0; i < 2; i++) {

          executor.trySubmit(() -> {

            transactions.executeWithoutResult(
                status -> {

                  jdbc.queryForObject(
                      "SELECT 1",
                      Integer.class);

                  occupied.countDown();

                  await(release);
                });

            return null;

          }).orElseThrow();
        }

        assertTrue(
            occupied.await(
                10,
                TimeUnit.SECONDS));

        assertEquals(
            2,

            datasource.getHikariPoolMXBean()
                .getActiveConnections());

        assertThrows(
            CannotGetJdbcConnectionException.class,

            () -> jdbc.queryForObject(
                "SELECT 1",
                Integer.class));

      } finally {

        release.countDown();
      }
    }

    assertEquals(
        1,
        jdbc.queryForObject(
            "SELECT 1",
            Integer.class));
  }

  @Test
  void externalWaitingDoesNotHoldDatabaseConnection()
      throws Exception {

    CountDownLatch rpcStarted = new CountDownLatch(2);

    CountDownLatch rpcRelease = new CountDownLatch(1);

    try (var executor = new BoundedExecutor(
        "safe-transaction",
        2,
        Duration.ofSeconds(5))) {

      try {

        for (int i = 0; i < 2; i++) {

          long jobId = 100L + i;

          executor.trySubmit(() -> {

            transactions.executeWithoutResult(
                status -> {

                  jdbc.update(
                      """
                          INSERT INTO execution_probe (
                              id,
                              status
                          )
                          VALUES (?, 'PREPARED')
                          """,
                      jobId);
                });

            assertFalse(
                TransactionSynchronizationManager
                    .isActualTransactionActive());

            rpcStarted.countDown();

            await(rpcRelease);

            transactions.executeWithoutResult(
                status -> {

                  jdbc.update(
                      """
                          UPDATE execution_probe
                          SET status = 'ACKNOWLEDGED'
                          WHERE id = ?
                          """,
                      jobId);
                });

            return null;

          }).orElseThrow();
        }

        assertTrue(
            rpcStarted.await(
                10,
                TimeUnit.SECONDS));

        assertEquals(
            0,

            datasource.getHikariPoolMXBean()
                .getActiveConnections());

        Integer probe = jdbc.queryForObject(
            "SELECT 1",
            Integer.class);

        assertEquals(
            1,
            probe);

      } finally {

        rpcRelease.countDown();
      }
    }

    Long acknowledged = jdbc.queryForObject(
        """
            SELECT count(*)
            FROM execution_probe
            WHERE status = 'ACKNOWLEDGED'
            """,
        Long.class);

    assertEquals(
        2L,
        acknowledged);
  }

  private static void await(
      CountDownLatch latch) {

    try {

      if (!latch.await(
          15,
          TimeUnit.SECONDS)) {

        throw new IllegalStateException(
            "Timed out waiting for test latch");
      }

    } catch (InterruptedException exception) {

      Thread.currentThread()
          .interrupt();

      throw new IllegalStateException(
          "Interrupted",
          exception);
    }
  }
}
