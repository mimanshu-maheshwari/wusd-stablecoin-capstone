package com.mm.wusd.telemetry;

import java.nio.file.Files;
import java.nio.file.Path;

import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;

public final class CgroupMetrics implements MeterBinder {

  private static final Path ROOT = Path.of("/sys/fs/cgroup");

  @Override
  public void bindTo(MeterRegistry registry) {
    Gauge.builder("wusd.cgroup.v2.available", this,
        ignored -> Files.isReadable(ROOT.resolve("cpu.stat")) && Files.isReadable(ROOT.resolve("memory.current")) ? 1
            : 0)
        .register(registry);

    Gauge.builder("wusd.cgroup.memory.current.bytes", this, ignored -> readNumber("memory.current")).register(registry);
    Gauge.builder("wusd.cgroup.memory.limit.bytes", this, ignored -> readNumber("memory.max")).register(registry);

    FunctionCounter.builder("wusd.cgroup.cpu.periods", this, ignored -> readField("cpu.stat", "nr_periods"))
        .register(registry);
    FunctionCounter.builder("wusd.cgroup.cpu.throttled.periods", this, ignored -> readField("cpu.stat", "nr_throttled"))
        .register(registry);
    FunctionCounter.builder("wusd.cgroup.cpu.throttled.seconds", this,
        ignored -> readField("cpu.stat", "throttled_usec") / 1_000_000.0).register(registry);
    FunctionCounter.builder("wusd.cgroup.memory.oom.kills", this, ignored -> readField("memory.events", "oom_kill"))
        .register(registry);
  }

  private double readNumber(String file) {
    try {
      return Double.parseDouble(Files.readString(ROOT.resolve(file)).trim());
    } catch (Exception unavailable) {
      return Double.NaN;
    }
  }

  private double readField(String file, String field) {
    try {
      for (String line : Files.readAllLines(ROOT.resolve(file))) {
        String[] parts = line.trim().split("\\s+");

        if (parts.length == 2 && field.equals(parts[0])) {
          return Double.parseDouble(parts[1]);
        }
      }
    } catch (Exception unavailable) {
      return Double.NaN;
    }

    return Double.NaN;
  }
}
