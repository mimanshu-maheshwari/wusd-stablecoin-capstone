package com.mm.wusd.bridge.cluster;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@ConditionalOnProperty(prefix = "wusd.cluster-workers", name = "enabled", havingValue = "true")
public class ClusterIngressGuard extends OncePerRequestFilter {

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String path = request.getServletPath();

    if ("POST".equals(request.getMethod()) && (path.equals("/api/v1/deposits") || path.startsWith("/api/v1/deposits/")
        || path.equals("/api/v1/demo") || path.startsWith("/api/v1/demo/"))) {

      response.sendError(HttpServletResponse.SC_FORBIDDEN, "Financial deposits must originate from Core Banking");
      return;
    }

    chain.doFilter(request, response);
  }
}
