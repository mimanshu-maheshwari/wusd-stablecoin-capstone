package com.mm.wusd.bank;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class BankAuthentication {

  private enum Scope {
    AUDIT,
    OPERATION,
    DEPOSIT,
    PAYOUT_AUTHORIZATION
  }

  private final Map<Scope, List<String>> credentials;

  @Autowired
  public BankAuthentication(Environment environment) {

    String audit = environment.getRequiredProperty("bank.security.audit-token");
    String operation = environment.getRequiredProperty("bank.security.operation-token");

    if (!environment.acceptsProfiles(Profiles.of("security"))) {
      credentials = legacyCredentials(audit, operation);
      return;
    }

    var configured = new EnumMap<Scope, List<String>>(Scope.class);

    configured.put(Scope.AUDIT, rotating(audit, environment.getProperty("bank.security.previous-audit-token", "")));
    configured.put(Scope.OPERATION,
        rotating(operation, environment.getProperty("bank.security.previous-operation-token", "")));
    configured.put(Scope.DEPOSIT, rotating(environment.getRequiredProperty("bank.security.deposit-token"), ""));
    configured.put(Scope.PAYOUT_AUTHORIZATION,
        rotating(environment.getRequiredProperty("bank.security.payout-authorization-token"), ""));

    Set<String> unique = new HashSet<>();

    for (List<String> values : configured.values()) {
      for (String value : values) {
        if (!value.matches("[0-9a-f]{64}") || !unique.add(value)) {
          throw new IllegalArgumentException("Invalid or reused banking credential");
        }
      }
    }

    credentials = Map.copyOf(configured);
  }

  // Preserve the existing constructor for development and direct tests.
  public BankAuthentication(String auditToken, String operationToken) {
    credentials = legacyCredentials(auditToken, operationToken);
  }

  private static Map<Scope, List<String>> legacyCredentials(String audit, String operation) {
    if (audit.length() < 32 || operation.length() < 32 || audit.equals(operation)) {
      throw new IllegalArgumentException("Distinct banking credentials are required");
    }

    return Map.of(
        Scope.AUDIT, List.of(audit),
        Scope.OPERATION, List.of(operation),
        Scope.DEPOSIT, List.of(operation),
        Scope.PAYOUT_AUTHORIZATION, List.of(operation));
  }

  private static List<String> rotating(String current, String previous) {
    List<String> tokens = new ArrayList<>();
    tokens.add(current);

    if (!previous.isBlank()) {
      tokens.add(previous);
    }

    return List.copyOf(tokens);
  }

  public void requireAudit(String authorization) {
    authenticate(authorization, Scope.AUDIT);
  }

  public void requireOperation(String authorization) {
    authenticate(authorization, Scope.OPERATION);
  }

  public void requireDeposit(String authorization) {
    authenticate(authorization, Scope.DEPOSIT);
  }

  public void requirePayoutAuthorization(String authorization) {
    authenticate(authorization, Scope.PAYOUT_AUTHORIZATION);
  }

  private void authenticate(String authorization, Scope required) {
    if (authorization == null || !authorization.startsWith("Bearer ") || authorization.length() > 256) {
      throw unauthorized();
    }

    byte[] supplied = authorization.substring(7).getBytes(StandardCharsets.UTF_8);

    boolean matchedRequired = false;
    boolean matchedOther = false;

    for (var entry : credentials.entrySet()) {
      for (String token : entry.getValue()) {
        boolean matches = MessageDigest.isEqual(supplied, token.getBytes(StandardCharsets.UTF_8));

        if (entry.getKey() == required) {
          matchedRequired |= matches;
        } else {
          matchedOther |= matches;
        }
      }
    }

    if (!matchedRequired) {
      throw new ResponseStatusException(
          matchedOther ? HttpStatus.FORBIDDEN : HttpStatus.UNAUTHORIZED,
          "Bank authorization denied");
    }
  }

  private static ResponseStatusException unauthorized() {
    return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Bank authentication required");
  }
}
