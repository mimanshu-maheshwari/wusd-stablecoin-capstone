package com.mm.wusd.telemetry;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.net.http.HttpRequest;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;

import org.junit.jupiter.api.Test;

class TracePropagationTest {

  @Test
  void propagatesTraceparentWithoutBaggage() {
    SpanContext context = SpanContext.createFromRemoteParent(
        "0123456789abcdef0123456789abcdef", "0123456789abcdef", TraceFlags.getSampled(), TraceState.getDefault());

    try (var ignored = Context.root().with(Span.wrap(context)).makeCurrent()) {
      var builder = HttpRequest.newBuilder(URI.create("http://localhost:8090"));

      Trace.inject(builder);

      var request = builder.build();

      assertEquals("00-0123456789abcdef0123456789abcdef-0123456789abcdef-01",
          request.headers().firstValue("traceparent").orElseThrow());

      assertFalse(request.headers().firstValue("baggage").isPresent());
      assertFalse(request.headers().firstValue("tracestate").isPresent());
    }
  }

  @Test
  void rejectsMalformedTraceContext() {
    assertFalse(Span.fromContext(Trace.extract("invalid-traceparent")).getSpanContext().isValid());
  }

  @Test
  void missingTraceparentStartsWithoutParent() {
    assertFalse(Span.fromContext(Trace.extract(null)).getSpanContext().isValid());
  }
}
