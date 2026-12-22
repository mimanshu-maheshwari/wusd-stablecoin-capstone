package com.mm.wusd.security;

import java.io.IOException;
import java.util.concurrent.Semaphore;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;

@AutoConfiguration
@Profile("security")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class ApplicationBoundaryConfiguration {

  @Bean
  ApplicationBoundary applicationBoundary(
      @Value("${spring.application.name}") String application,
      @Value("${wusd.security.max-http-in-flight:32}") int maxInFlight,
      @Value("${wusd.security.http-requests-per-second:250}") int requestsPerSecond,
      @Value("${wusd.security.max-body-bytes:1048576}") long maxBodyBytes) {

    return new ApplicationBoundary(application, maxInFlight, requestsPerSecond, maxBodyBytes);
  }

  @Order(Ordered.HIGHEST_PRECEDENCE + 20)
  static final class ApplicationBoundary extends OncePerRequestFilter {

    private final boolean bank;
    private final Semaphore concurrent;
    private final int rate;
    private final long maxBodyBytes;

    private long windowStarted = System.nanoTime();
    private int admitted;

    ApplicationBoundary(String application, int maxInFlight, int rate, long maxBodyBytes) {

      if (maxInFlight <= 0 || rate <= 0 || maxBodyBytes <= 0) {
        throw new IllegalArgumentException("Invalid ingress capacity");
      }

      bank = "core-banking-simulator".equals(application);

      if (!bank && !"wusd-bridge".equals(application)) {
        throw new IllegalArgumentException("Unknown application security boundary");
      }

      concurrent = new Semaphore(maxInFlight);
      this.rate = rate;
      this.maxBodyBytes = maxBodyBytes;
    }

    private synchronized boolean admitRate() {

      long now = System.nanoTime();

      if (now - windowStarted >= 1_000_000_000L) {
        windowStarted = now;
        admitted = 0;
      }

      if (admitted >= rate) {
        return false;
      }

      admitted++;

      return true;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {

      String path = request.getServletPath();
      String method = request.getMethod();

      if (!allowed(method, path)) {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        return;
      }

      if ("POST".equals(method) || "PUT".equals(method)) {

        long length = request.getContentLengthLong();

        if (length < 0) {
          response.setStatus(411);
          return;
        }

        if (length > maxBodyBytes) {
          response.setStatus(413);
          return;
        }

        String contentType = request.getContentType();

        if (length > 0 && (contentType == null
            || !contentType.toLowerCase(java.util.Locale.ROOT).startsWith("application/json"))) {
          response.setStatus(415);
          return;
        }
      }

      if (!admitRate() || !concurrent.tryAcquire()) {
        response.setHeader("Retry-After", "1");
        response.setStatus(429);
        return;
      }

      try {
        response.setHeader("Cache-Control", "no-store");
        chain.doFilter(request, response);
      } finally {
        concurrent.release();
      }
    }

    private boolean allowed(String method, String path) {

      if (bank) {
        return ("POST".equals(method)
            && (path.equals("/api/v1/fiat-deposits") || path.equals("/api/v1/payout-authorizations")))
            || ("PUT".equals(method) && (path.matches("/api/v1/fiat-payouts/[^/]{1,768}")
                || path.matches("/api/v1/mint-settlements/[^/]{1,384}")))
            || ("GET".equals(method) && path.equals("/internal/v1/audit/ledger-snapshot"));
      }

      return ("GET".equals(method) && path.equals("/api/v1/hello"))
          || ("POST".equals(method) && path.equals("/api/v1/incidents"))
          || ("POST".equals(method) && path
              .matches("/api/v1/incidents/[0-9a-fA-F-]{36}/(investigate|evidence|proposals|decision|execute|resolve)"))
          || ("GET".equals(method) && path.matches("/api/v1/incidents/[0-9a-fA-F-]{36}(/(history|verify-history))?"));
    }
  }
}
