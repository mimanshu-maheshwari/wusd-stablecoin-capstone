package com.mm.wusd.telemetry;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

public final class LedgerSampler {

  private final JdbcTemplate jdbc;
  private final TransactionTemplate transactions;
  private final String sql;
  private final Set<String> measures;

  private final AtomicReference<Snapshot> snapshot = new AtomicReference<>(new Snapshot(Map.of(), false, 0));

  public LedgerSampler(JdbcTemplate jdbc, PlatformTransactionManager manager, MeterRegistry meters, Resource resource,
      Set<String> measures) throws IOException {
    this.jdbc = jdbc;
    this.transactions = new TransactionTemplate(manager);
    this.transactions.setReadOnly(true);
    this.transactions.setTimeout(3);
    this.measures = Set.copyOf(measures);

    try (var stream = resource.getInputStream()) {
      this.sql = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
    }

    for (String measure : this.measures) {
      if (!measure.matches("[a-z][a-z0-9_]*")) {
        throw new IllegalArgumentException("Invalid ledger metric name");
      }

      Gauge.builder("wusd.ledger." + measure, this, sampler -> sampler.value(measure)).register(meters);
    }

    Gauge.builder("wusd.ledger.sample.success", this, sampler -> sampler.snapshot.get().success() ? 1 : 0)
        .register(meters);

    Gauge.builder("wusd.ledger.last.success.timestamp.seconds", this, sampler -> sampler.snapshot.get().lastSuccess())
        .register(meters);
  }

  @Scheduled(fixedDelayString = "${wusd.observability.ledger.poll-ms:15000}")
  public void sample() {
    try {
      Map<String, Double> values = transactions.execute(status -> {
        jdbc.execute("SET LOCAL statement_timeout = '1500ms'");

        Map<String, Double> result = new HashMap<>();

        for (var row : jdbc.query(sql, (rs, index) -> {
          String name = rs.getString("name");
          double value = rs.getDouble("value");

          return Map.entry(name, rs.wasNull() ? Double.NaN : value);
        })) {

          if (result.put(row.getKey(), row.getValue()) != null) {
            throw new IllegalStateException("Duplicate ledger measurement");
          }
        }

        if (!result.keySet().equals(measures)) {
          throw new IllegalStateException("Unexpected ledger measurement set");
        }

        return Map.copyOf(result);
      });

      if (values == null) {
        throw new IllegalStateException("Ledger snapshot unavailable");
      }

      snapshot.set(new Snapshot(values, true, Instant.now().getEpochSecond()));
    } catch (RuntimeException failure) {
      long lastSuccess = snapshot.get().lastSuccess();

      // Unknown is not zero. Preserve only the last successful observation time.
      snapshot.set(new Snapshot(Map.of(), false, lastSuccess));
      Trace.event("ledger.sampling.failed");
    }
  }

  public double value(String name) {
    Snapshot current = snapshot.get();

    return current.success() ? current.values().getOrDefault(name, Double.NaN) : Double.NaN;
  }

  private record Snapshot(Map<String, Double> values, boolean success, long lastSuccess) {
  }
}
