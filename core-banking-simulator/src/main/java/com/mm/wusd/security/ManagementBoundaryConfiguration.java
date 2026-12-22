package com.mm.wusd.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Set;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.autoconfigure.web.ManagementContextConfiguration;
import org.springframework.boot.actuate.autoconfigure.web.ManagementContextType;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;

@ManagementContextConfiguration(value = ManagementContextType.CHILD, proxyBeanMethods = false)
@Profile("security")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class ManagementBoundaryConfiguration {

  @Bean
  ManagementBoundary managementBoundary(@Value("${wusd.security.metrics-token:}") String token) {
    return new ManagementBoundary(token);
  }

  @Order(Ordered.HIGHEST_PRECEDENCE + 10)
  static final class ManagementBoundary extends OncePerRequestFilter {

    private static final Set<String> HEALTH = Set.of(
        "/actuator/health",
        "/actuator/health/liveness",
        "/actuator/health/readiness");

    private final byte[] expected;

    ManagementBoundary(String token) {

      if (!token.matches("[0-9a-f]{64}")) {
        throw new IllegalArgumentException("A dedicated management credential is required");
      }

      expected = ("Bearer " + token).getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {

      String path = request.getServletPath();

      if (!"GET".equals(request.getMethod())) {
        response.setStatus(403);
        return;
      }

      if (HEALTH.contains(path)) {
        response.setHeader("Cache-Control", "no-store");
        chain.doFilter(request, response);
        return;
      }

      if (!path.equals("/actuator/prometheus")
          && !path.equals("/actuator/metrics")
          && !path.startsWith("/actuator/metrics/")) {
        response.setStatus(403);
        return;
      }

      String authorization = request.getHeader("Authorization");

      if (authorization == null
          || authorization.length() > 256
          || !MessageDigest.isEqual(expected, authorization.getBytes(StandardCharsets.UTF_8))) {
        response.setHeader("WWW-Authenticate", "Bearer");
        response.setStatus(401);
        return;
      }

      response.setHeader("Cache-Control", "no-store");
      chain.doFilter(request, response);
    }
  }
}
