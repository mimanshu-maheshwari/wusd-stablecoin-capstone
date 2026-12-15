package com.mm.wusd.bridge.incident;

import static com.mm.wusd.bridge.incident.IncidentModel.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
@ConditionalOnProperty(prefix = "wusd.incident", name = "enabled", havingValue = "true", matchIfMissing = false)
public class IncidentAuthentication {

  private final List<Credential> credentials;

  public IncidentAuthentication(
      @Value("${wusd.incident.maker-token}") String makerToken,

      @Value("${wusd.incident.checker-token}") String checkerToken,

      @Value("${wusd.incident.executor-token}") String executorToken,

      @Value("${wusd.incident.verifier-token}") String verifierToken) {

    var tokens = List.of(
        makerToken,
        checkerToken,
        executorToken,
        verifierToken);

    if (new HashSet<>(tokens).size() != 4) {

      throw new IllegalArgumentException(
          "Incident credentials must be distinct");
    }

    for (String token : tokens) {

      if (token.length() < 32) {

        throw new IllegalArgumentException(
            "Incident token is too short");
      }
    }

    credentials = List.of(
        new Credential(
            makerToken,
            new Actor(
                "maker-dev",
                Role.MAKER)),

        new Credential(
            checkerToken,
            new Actor(
                "checker-dev",
                Role.CHECKER)),

        new Credential(
            executorToken,
            new Actor(
                "executor-dev",
                Role.EXECUTOR)),

        new Credential(
            verifierToken,
            new Actor(
                "verifier-dev",
                Role.VERIFIER)));
  }

  public Actor authenticate(String authorization) {

    if (authorization == null
        || !authorization.startsWith("Bearer ")) {

      throw unauthorized();
    }

    byte[] supplied = authorization.substring(7).getBytes(StandardCharsets.UTF_8);

    Actor matched = null;

    for (Credential credential : credentials) {

      if (MessageDigest.isEqual(
          supplied,
          credential.token()
              .getBytes(StandardCharsets.UTF_8))) {

        matched = credential.actor();
      }
    }

    if (matched == null) {

      throw unauthorized();
    }

    return matched;
  }

  private ResponseStatusException unauthorized() {

    return new ResponseStatusException(
        HttpStatus.UNAUTHORIZED,
        "Invalid incident credential");
  }

  private record Credential(
      String token,
      Actor actor) {
  }
}
