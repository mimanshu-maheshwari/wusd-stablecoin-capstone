package com.mm.wusd.bridge.incident;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTypeValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.mm.wusd.bridge.incident.IncidentModel.Actor;
import com.mm.wusd.bridge.incident.IncidentModel.Role;

public final class IncidentJwt {

  private static final String ACCESS_TOKEN_TYPE = "at+jwt";

  private static final Map<String, Role> ROLES = Map.of(
      "incident:maker", Role.MAKER,
      "incident:checker", Role.CHECKER,
      "incident:executor", Role.EXECUTOR,
      "incident:verifier", Role.VERIFIER);

  private final JwtDecoder decoder;
  private final String audience;

  public IncidentJwt(String issuer, String audience, String publicKeyFile, String jwksUri) {

    if (issuer.isBlank() || audience.isBlank() || !URI.create(issuer).getScheme().equalsIgnoreCase("https")) {
      throw new IllegalArgumentException("A trusted HTTPS issuer and audience are required");
    }

    NimbusJwtDecoder configured;

    if (!jwksUri.isBlank()) {
      if (!"https".equalsIgnoreCase(URI.create(jwksUri).getScheme())) {
        throw new IllegalArgumentException("JWKS requires HTTPS");
      }

      var factory = new SimpleClientHttpRequestFactory();
      factory.setConnectTimeout(Duration.ofSeconds(2));
      factory.setReadTimeout(Duration.ofSeconds(5));

      configured = NimbusJwtDecoder.withJwkSetUri(jwksUri)
          .jwsAlgorithm(SignatureAlgorithm.RS256)
          .validateType(false)
          .restOperations(new RestTemplate(factory))
          .build();

    } else {
      configured = NimbusJwtDecoder.withPublicKey(readPublicKey(publicKeyFile))
          .signatureAlgorithm(SignatureAlgorithm.RS256)
          .validateType(false)
          .build();
    }

    configured.setJwtValidator(JwtValidators.createDefaultWithValidators(
        new JwtIssuerValidator(issuer), new JwtTypeValidator(ACCESS_TOKEN_TYPE)));

    decoder = configured;
    this.audience = audience;
  }

  // Used by focused validation tests.
  IncidentJwt(JwtDecoder decoder, String audience) {
    this.decoder = decoder;
    this.audience = audience;
  }

  public Actor authenticate(String authorization) {

    if (authorization == null || !authorization.startsWith("Bearer ") || authorization.length() > 16384) {
      throw invalid();
    }

    final Jwt jwt;

    try {
      jwt = decoder.decode(authorization.substring(7));
    } catch (JwtException | IllegalArgumentException exception) {
      throw invalid();
    }

    if (!ACCESS_TOKEN_TYPE.equals(jwt.getHeaders().get("typ"))
        || jwt.getAudience() == null || !jwt.getAudience().contains(audience)
        || jwt.getSubject() == null || jwt.getSubject().isBlank()
        || jwt.getIssuer() == null || jwt.getIssuedAt() == null || jwt.getExpiresAt() == null
        || !jwt.getExpiresAt().isAfter(jwt.getIssuedAt())
        || Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt()).compareTo(Duration.ofMinutes(5)) > 0) {
      throw invalid();
    }

    Object value = jwt.getClaims().get("scope");

    if (!(value instanceof String scope)) {
      throw forbidden();
    }

    var roles = java.util.Arrays.stream(scope.split("\\s+"))
        .filter(ROLES::containsKey)
        .map(ROLES::get)
        .distinct()
        .toList();

    if (roles.size() != 1) {
      throw forbidden();
    }

    String actorId = stableActorId(jwt.getIssuer().toString(), jwt.getSubject());

    return new Actor(actorId, roles.getFirst());
  }

  private static String stableActorId(String issuer, String subject) {
    try {
      byte[] bytes = (issuer + "\n" + subject).getBytes(StandardCharsets.UTF_8);
      return "oidc:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (Exception exception) {
      throw new IllegalStateException("Unable to derive principal identity");
    }
  }

  private static RSAPublicKey readPublicKey(String filename) {
    try {
      String pem = Files.readString(Path.of(filename))
          .replace("-----BEGIN PUBLIC KEY-----", "")
          .replace("-----END PUBLIC KEY-----", "")
          .replaceAll("\\s", "");

      byte[] encoded = Base64.getDecoder().decode(pem);

      return (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(encoded));

    } catch (Exception exception) {
      throw new IllegalStateException("Incident verification key unavailable");
    }
  }

  private static ResponseStatusException invalid() {
    return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid incident access token");
  }

  private static ResponseStatusException forbidden() {
    return new ResponseStatusException(HttpStatus.FORBIDDEN, "Exactly one incident role is required");
  }
}
