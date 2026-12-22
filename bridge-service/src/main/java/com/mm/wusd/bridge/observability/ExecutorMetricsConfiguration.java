package com.mm.wusd.bridge.observability;

import java.util.Locale;

import com.mm.wusd.bridge.concurrency.Workload;
import com.mm.wusd.bridge.concurrency.WorkloadExecutors;

import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.MeterBinder;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = { "wusd.observability.enabled", "wusd.concurrency.enabled" }, havingValue = "true")
public class ExecutorMetricsConfiguration {

  @Bean
  MeterBinder workloadMetrics(WorkloadExecutors executors) {
    return registry -> {
      for (Workload workload : Workload.values()) {
        String name = workload.name().toLowerCase(Locale.ROOT);

        Gauge.builder("wusd.executor.capacity", executors, e -> e.metrics(workload).capacity()).tag("workload", name)
            .register(registry);
        Gauge.builder("wusd.executor.in.flight", executors, e -> e.metrics(workload).inFlight()).tag("workload", name)
            .register(registry);
        Gauge.builder("wusd.executor.available", executors, e -> e.availableCapacity(workload)).tag("workload", name)
            .register(registry);

        FunctionCounter.builder("wusd.executor.accepted", executors, e -> e.metrics(workload).accepted())
            .tag("workload", name).register(registry);
        FunctionCounter.builder("wusd.executor.rejected", executors, e -> e.metrics(workload).rejected())
            .tag("workload", name).register(registry);
        FunctionCounter.builder("wusd.executor.completed", executors, e -> e.metrics(workload).completed())
            .tag("workload", name).register(registry);
        FunctionCounter.builder("wusd.executor.failed", executors, e -> e.metrics(workload).failed())
            .tag("workload", name).register(registry);
      }
    };
  }
}
