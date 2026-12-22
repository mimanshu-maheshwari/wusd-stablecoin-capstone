package com.mm.wusd.bridge;

import java.time.Duration;
import java.time.Instant;

import com.mm.wusd.bridge.audit.AuditJob;
import com.mm.wusd.bridge.audit.AuditModel;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@SpringBootApplication
public class BridgeServiceApplication {

  private static final Logger LOG = LoggerFactory.getLogger(BridgeServiceApplication.class);

  public static void main(String[] args) {
    String mode = System.getenv().getOrDefault("WUSD_PROCESS_MODE", "service");
    switch (mode) {
      case "service" -> SpringApplication.run(BridgeServiceApplication.class, args);
      case "migrate" -> runMigration(args);
      case "audit" -> System.exit(runAudit(args));
      default -> throw new IllegalArgumentException("Unknown process mode: " + mode);
    }
  }

  private static void runMigration(String[] args) {
    try (var context = new SpringApplicationBuilder(BridgeServiceApplication.class)
        .web(WebApplicationType.NONE)
        .run(args)) {
      LOG.info("Bridge migration application completed");
    }
  }

  private static int runAudit(String[] args) {
    try (var context = new SpringApplicationBuilder(BridgeServiceApplication.class)
        .web(WebApplicationType.NONE)
        .run(args)) {
      String configuredCutoff = context
          .getEnvironment()
          .getProperty("wusd.audit.as-of", "");
      long lagSeconds = context
          .getEnvironment()
          .getProperty("wusd.audit.cutoff-lag-seconds", Long.class, 300L);

      Instant cutoff = configuredCutoff.isBlank()
          ? Instant.now().minus(Duration.ofSeconds(lagSeconds))
          : Instant.parse(configuredCutoff);

      AuditModel.Report report = context.getBean(AuditJob.class).runAt(cutoff);

      LOG.info("Independent audit run={} cutoff={} state={} findings={} pending={}",
          report.runId(), cutoff, report.state(), report.findings().size(), report.pendingCount());

      return report.state() == AuditModel.State.PASS ? 0 : 2;
    }
  }
}
