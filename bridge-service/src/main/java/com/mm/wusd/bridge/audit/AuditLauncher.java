package com.mm.wusd.bridge.audit;

import java.time.Duration;
import java.time.Instant;

import com.mm.wusd.bridge.audit.AuditModel.Report;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnProperty(prefix = "wusd.audit", name = { "enabled", "run-once" }, havingValue = "true")
public class AuditLauncher {

  private static final Logger log = LoggerFactory.getLogger(AuditLauncher.class);

  @Bean
  ApplicationRunner runIndependentAudit(
      AuditJob job,
      @Value("${wusd.audit.as-of:}") String asOf) {

    return args -> {

      Instant cutoff = asOf.isBlank()
          ? Instant.now().minus(
              Duration.ofMinutes(5))
          : Instant.parse(asOf);

      Report report = job.runAt(cutoff);

      log.info(
          "Independent audit run={} state={} "
              + "findings={} pending={} cutoff={}",
          report.runId(),
          report.state(),
          report.findings().size(),
          report.pendingCount(),
          cutoff);
    };
  }
}
