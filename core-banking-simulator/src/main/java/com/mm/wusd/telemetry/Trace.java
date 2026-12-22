package com.mm.wusd.telemetry;

import java.net.http.HttpRequest;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.TextMapGetter;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

public final class Trace implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(Trace.class);

  private static final W3CTraceContextPropagator PROPAGATOR = W3CTraceContextPropagator.getInstance();

  private static final TextMapGetter<String> GETTER = new TextMapGetter<>() {
    @Override
    public Iterable<String> keys(String carrier) {
      return List.of("traceparent");
    }

    @Override
    public String get(String carrier, String key) {
      return "traceparent".equalsIgnoreCase(key) ? carrier : null;
    }
  };

  private final Span span;
  private final Scope scope;
  private final String previousTraceId;
  private final String previousSpanId;

  private Trace(Span span) {
    this.span = span;
    this.previousTraceId = MDC.get("trace_id");
    this.previousSpanId = MDC.get("span_id");
    this.scope = span.makeCurrent();

    var context = span.getSpanContext();

    if (context.isValid()) {
      MDC.put("trace_id", context.getTraceId());
      MDC.put("span_id", context.getSpanId());
    } else {
      MDC.remove("trace_id");
      MDC.remove("span_id");
    }
  }

  public static Trace start(String name, SpanKind kind, Context parent) {
    Span span = GlobalOpenTelemetry.getTracer("wusd-observability")
        .spanBuilder(name).setSpanKind(kind).setParent(parent).startSpan();

    return new Trace(span);
  }

  public static Trace root(String name, SpanKind kind) {
    return start(name, kind, Context.root());
  }

  public static Context extract(String traceparent) {
    if (traceparent == null || traceparent.length() > 128) {
      return Context.root();
    }

    return PROPAGATOR.extract(Context.root(), traceparent, GETTER);
  }

  public static String traceparent() {
    Map<String, String> carrier = new HashMap<>();

    PROPAGATOR.inject(Context.current(), carrier, (target, key, value) -> {
      if ("traceparent".equalsIgnoreCase(key)) {
        target.put(key, value);
      }
    });

    return carrier.get("traceparent");
  }

  public static void inject(HttpRequest.Builder builder) {
    String parent = traceparent();

    if (parent != null) {
      builder.setHeader("traceparent", parent);
    }
  }

  public static <T> T call(String operation, Supplier<T> supplier) {
    try (Trace trace = start(operation, SpanKind.INTERNAL, Context.current())) {
      try {
        return supplier.get();
      } catch (RuntimeException | Error failure) {
        trace.failed();
        throw failure;
      }
    }
  }

  public void failed() {
    // Deliberately do not record raw exception messages or stack traces.
    span.setStatus(StatusCode.ERROR);
  }

  public void outcome(Enum<?> outcome) {
    span.setAttribute("wusd.outcome", outcome.name());
  }

  public static void event(String event) {
    // Callers must supply constant event names, never request-derived values.
    LOG.debug("event={}", event);
  }

  @Override
  public void close() {
    try {
      scope.close();
    } finally {
      span.end();
      restore("trace_id", previousTraceId);
      restore("span_id", previousSpanId);
    }
  }

  private static void restore(String key, String value) {
    if (value == null) {
      MDC.remove(key);
    } else {
      MDC.put(key, value);
    }
  }
}
