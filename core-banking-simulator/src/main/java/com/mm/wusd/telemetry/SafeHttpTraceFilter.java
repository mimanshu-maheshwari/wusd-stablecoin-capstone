package com.mm.wusd.telemetry;

import java.io.IOException;

import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.web.filter.OncePerRequestFilter;

public final class SafeHttpTraceFilter extends OncePerRequestFilter {

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return request.getServletPath().startsWith("/actuator");
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String path = request.getServletPath();
    String operation = operation(path);

    boolean internalCall = path.startsWith("/api/v1/fiat-payouts/") || path.startsWith("/api/v1/mint-settlements/");

    Context parent = internalCall ? Trace.extract(request.getHeader("traceparent")) : Context.root();

    try (Trace trace = Trace.start(operation, SpanKind.SERVER, parent)) {
      try {
        chain.doFilter(request, response);

        if (response.getStatus() >= 500) {
          trace.failed();
        }

        Trace.event("http.request.completed");
      } catch (IOException | ServletException | RuntimeException | Error failure) {
        trace.failed();
        throw failure;
      }
    }
  }

  private String operation(String path) {
    if (path.equals("/api/v1/fiat-deposits")) {
      return "http.bank.deposit";
    }

    if (path.startsWith("/api/v1/fiat-payouts/")) {
      return "http.bank.payout";
    }

    if (path.startsWith("/api/v1/mint-settlements/")) {
      return "http.bank.mint_settlement";
    }

    if (path.equals("/api/v1/payout-authorizations")) {
      return "http.bank.payout_authorization";
    }

    if (path.equals("/internal/v1/audit/ledger-snapshot")) {
      return "http.bank.audit_snapshot";
    }

    if (path.startsWith("/api/v1/incidents")) {
      return "http.bridge.incident";
    }

    if (path.startsWith("/api/v1/deposits")) {
      return "http.bridge.deposit";
    }

    return "http.other";
  }
}
