package com.mm.wusd.bank;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class BankAuthentication {

  private final byte[] auditToken;
  private final byte[] operationToken;

  public BankAuthentication(
      @Value("${bank.security.audit-token}") String auditToken,

      @Value("${bank.security.operation-token}") String operationToken) {

    if (auditToken.length() < 32
        || operationToken.length() < 32) {

      throw new IllegalArgumentException(
          "Bank tokens must contain at least 32 characters");
    }

    if (auditToken.equals(operationToken)) {

      throw new IllegalArgumentException(
          "Bank credentials must be different");
    }

    this.auditToken = bytes(auditToken);

    this.operationToken = bytes(operationToken);
  }

  public void requireAudit(String authorization) {
    authenticate(authorization, auditToken);
  }

  public void requireOperation(String authorization) {
    authenticate(authorization, operationToken);
  }

  private void authenticate(
      String authorization,
      byte[] expected) {

    if (authorization == null
        || !authorization.startsWith("Bearer ")) {

      throw new ResponseStatusException(
          HttpStatus.UNAUTHORIZED,
          "Bearer credential required");
    }

    byte[] supplied = bytes(
        authorization.substring(7));

    if (!MessageDigest.isEqual(expected, supplied)) {

      throw new ResponseStatusException(
          HttpStatus.UNAUTHORIZED,
          "Invalid banking credential");
    }
  }

  private static byte[] bytes(String value) {

    return value.getBytes(
        StandardCharsets.UTF_8);
  }
}
