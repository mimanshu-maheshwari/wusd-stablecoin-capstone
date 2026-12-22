package com.mm.wusd.bridge.incident;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import com.mm.wusd.bridge.incident.IncidentModel.Actor;
import com.mm.wusd.bridge.incident.IncidentModel.Role;

@Component
@ConditionalOnProperty(prefix = "wusd.incident", name = "enabled", havingValue = "true", matchIfMissing = false)
public class IncidentAuthentication {

  private final List<Credential> credentials;
  private final IncidentJwt jwt;

  @Autowired
  public IncidentAuthentication(Environment environment) {

    if (environment.acceptsProfiles(Profiles.of("security"))) {
      credentials = List.of();

      jwt = new IncidentJwt(
          environment.getRequiredProperty("wusd.incident.jwt.issuer"),
          environment.getRequiredProperty("wusd.incident.jwt.audience"),
          environment.getProperty("wusd.incident.jwt.public-key-file", ""),
          environment.getProperty("wusd.incident.jwt.jwks-uri", ""));

    } else {
      jwt = null;

      credentials = legacyCredentials(
          environment.getRequiredProperty("wusd.incident.maker-token"),
          environment.getRequiredProperty("wusd.incident.checker-token"),
          environment.getRequiredProperty("wusd.incident.executor-token"),
          environment.getRequiredProperty("wusd.incident.verifier-token"));
    }
  }

  public IncidentAuthentication(String makerToken, String checkerToken, String executorToken, String verifierToken) {
    jwt = null;
    credentials = legacyCredentials(makerToken, checkerToken, executorToken, verifierToken);
  }

  private static List<Credential> legacyCredentials(String makerToken, String checkerToken, String executorToken,
      String verifierToken) {

    var tokens = List.of(makerToken, checkerToken, executorToken, verifierToken);

    if (new HashSet<>(tokens).size() != 4 || tokens.stream().anyMatch(token -> token.length() < 32)) {
      throw new IllegalArgumentException("Distinct incident credentials are required");
    }

    return List.of(
        new Credential(makerToken, new Actor("maker-dev", Role.MAKER)),
        new Credential(checkerToken, new Actor("checker-dev", Role.CHECKER)),
        new Credential(executorToken, new Actor("executor-dev", Role.EXECUTOR)),
        new Credential(verifierToken, new Actor("verifier-dev", Role.VERIFIER)));
  }

  public Actor authenticate(String authorization) {

    if (jwt != null) {
      return jwt.authenticate(authorization);
    }

    if (authorization == null || !authorization.startsWith("Bearer ")) {
      throw unauthorized();
    }

    byte[] supplied = authorization.substring(7).getBytes(StandardCharsets.UTF_8);
    Actor matched = null;

    for (Credential credential : credentials) {
      if (MessageDigest.isEqual(supplied, credential.token().getBytes(StandardCharsets.UTF_8))) {
        matched = credential.actor();
      }
    }

    if (matched == null) {
      throw unauthorized();
    }

    return matched;
  }

  private static ResponseStatusException unauthorized() {
    return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid incident credential");
  }

  private record Credential(String token, Actor actor) {
  }
}
