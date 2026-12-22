package com.mm.wusd.telemetry;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Set;
import java.util.UUID;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

import org.testcontainers.postgresql.PostgreSQLContainer;

class LedgerSamplerIntegrationTest {

  @Test
  void unknownDatabaseStateNeverBecomesZeroBacklog() throws Exception {
    try (var postgres = new PostgreSQLContainer("postgres:17-alpine").withDatabaseName("telemetry_test")
        .withUsername("test").withPassword("test")) {
      postgres.start();

      HikariConfig config = new HikariConfig();
      config.setJdbcUrl(postgres.getJdbcUrl());
      config.setUsername(postgres.getUsername());
      config.setPassword(postgres.getPassword());
      config.setMaximumPoolSize(2);
      config.setConnectionTimeout(1000);

      try (var datasource = new HikariDataSource(config)) {
        var registry = new SimpleMeterRegistry();
        Flyway.configure().dataSource(datasource).locations("classpath:db/migration").load().migrate();

        JdbcTemplate jdbc = new JdbcTemplate(datasource);

        LedgerSampler sampler = new LedgerSampler(jdbc, new DataSourceTransactionManager(datasource), registry,
            new ByteArrayResource("SELECT 'test_backlog' AS name, 7::double precision AS value"
                .getBytes(java.nio.charset.StandardCharsets.UTF_8)),
            Set.of("test_backlog"));

        assertTrue(Double.isNaN(sampler.value("test_backlog")));

        sampler.sample();

        assertEquals(7.0, sampler.value("test_backlog"));
        assertEquals(1.0, registry.get("wusd.ledger.sample.success").gauge().value());

        datasource.close();

        sampler.sample();

        assertTrue(Double.isNaN(sampler.value("test_backlog")));
        assertEquals(0.0, registry.get("wusd.ledger.sample.success").gauge().value());
      }
    }
  }

  @Test
  void realAuditSchemaRepresentedAsBlockedNotPass() throws Exception {
    try (var postgres = new PostgreSQLContainer("postgres:17-alpine").withUsername("test").withPassword("test")) {
      postgres.start();

      HikariConfig config = new HikariConfig();
      config.setJdbcUrl(postgres.getJdbcUrl());
      config.setUsername(postgres.getUsername());
      config.setPassword(postgres.getPassword());

      try (var datasource = new HikariDataSource(config)) {
        Flyway.configure().dataSource(datasource).locations("classpath:db/migration").load().migrate();

        JdbcTemplate jdbc = new JdbcTemplate(datasource);

        jdbc.update("""
            INSERT INTO wusd_audit_run (run_id, cutoff_at, chain_id, contract_address, state, finding_count)
            VALUES (?, now(), 1337, ?, 'BLOCKED', 1)
            """, UUID.randomUUID(), "0x" + "2".repeat(40));

        String sql;

        try (var input = new ClassPathResource("observability/ledger.sql").getInputStream()) {
          sql = new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }

        var results = jdbc.query(sql, (rs, row) -> java.util.Map.entry(rs.getString("name"), rs.getDouble("value")))
            .stream()
            .collect(java.util.stream.Collectors.toMap(java.util.Map.Entry::getKey, java.util.Map.Entry::getValue));

        assertEquals(1.0, results.get("audit_latest_blocked"));
        assertEquals(0.0, results.get("audit_latest_pass"));
        assertEquals(1.0, results.get("audit_findings"));
      }
    }
  }
}
