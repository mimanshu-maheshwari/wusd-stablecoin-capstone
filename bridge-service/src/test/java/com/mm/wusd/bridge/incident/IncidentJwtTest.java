package com.mm.wusd.bridge.incident;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;

class IncidentJwtTest {

  private static final String ISSUER = "https://wusd.local/issuer";
  private static final String AUDIENCE = "wusd-incident-api";

  @TempDir
  Path temporary;

  private KeyPair keys;
  private IncidentJwt authentication;

  @BeforeEach
  void setup() throws Exception {

    KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(2048);

    keys = generator.generateKeyPair();

    String pem = "-----BEGIN PUBLIC KEY-----\n"
        + Base64.getMimeEncoder(64, new byte[] { '\n' }).encodeToString(keys.getPublic().getEncoded())
        + "\n-----END PUBLIC KEY-----\n";

    Path publicKey = temporary.resolve("issuer.pem");

    Files.writeString(publicKey, pem);

    authentication = new IncidentJwt(ISSUER, AUDIENCE, publicKey.toString(), "");
  }

  @Test
  void validatesSignedAccessToken() throws Exception {

    var actor = authentication
        .authenticate("Bearer " + token(keys, ISSUER, AUDIENCE, "employee-1", "incident:maker", 120));

    assertEquals(IncidentModel.Role.MAKER, actor.role());
    assertTrue(actor.id().startsWith("oidc:"));
  }

  @Test
  void sameSubjectHasIdenticalActorIdentityAcrossRoles() throws Exception {

    var maker = authentication
        .authenticate("Bearer " + token(keys, ISSUER, AUDIENCE, "employee-1", "incident:maker", 120));
    var checker = authentication
        .authenticate("Bearer " + token(keys, ISSUER, AUDIENCE, "employee-1", "incident:checker", 120));

    assertEquals(maker.id(), checker.id());

    assertThrows(ResponseStatusException.class, () -> IncidentIdentity.requireDifferentActor(maker.id(), checker));
  }

  @Test
  void rejectsWrongAudience() throws Exception {

    String token = token(keys, ISSUER, "another-api", "employee-1", "incident:maker", 120);

    assertUnauthorized(token);
  }

  @Test
  void rejectsWrongIssuer() throws Exception {

    String token = token(keys, "https://wrong.example/issuer", AUDIENCE, "employee-1", "incident:maker", 120);

    assertUnauthorized(token);
  }

  @Test
  void rejectsExpiredToken() throws Exception {

    String token = token(keys, ISSUER, AUDIENCE, "employee-1", "incident:maker", -180);

    assertUnauthorized(token);
  }

  @Test
  void rejectsExcessiveLifetime() throws Exception {

    String token = token(keys, ISSUER, AUDIENCE, "employee-1", "incident:maker", 3600);

    assertUnauthorized(token);
  }

  @Test
  void rejectsMultipleIncidentRoles() throws Exception {

    String token = token(keys, ISSUER, AUDIENCE, "employee-1", "incident:maker incident:checker", 120);

    ResponseStatusException failure = assertThrows(ResponseStatusException.class,
        () -> authentication.authenticate("Bearer " + token));

    assertEquals(403, failure.getStatusCode().value());
  }

  @Test
  void rejectsSignatureFromUntrustedKey() throws Exception {

    KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(2048);

    String token = token(generator.generateKeyPair(), ISSUER, AUDIENCE, "employee-1", "incident:maker", 120);

    assertUnauthorized(token);
  }

  private void assertUnauthorized(String token) {

    ResponseStatusException failure = assertThrows(ResponseStatusException.class,
        () -> authentication.authenticate("Bearer " + token));

    assertEquals(401, failure.getStatusCode().value());
  }

  private static String token(KeyPair signer, String issuer, String audience, String subject, String scope,
      long lifetime) throws Exception {

    long now = Instant.now().getEpochSecond();
    long issued = lifetime < 0 ? now - 300 : now;

    String header = """
        {"alg":"RS256","typ":"at+jwt"}
        """;

    String payload = """
        {"iss":"%s","aud":["%s"],"sub":"%s","scope":"%s","iat":%d,"exp":%d}
        """.formatted(issuer, audience, subject, scope, issued, now + lifetime);

    String signingInput = encode(header.getBytes(StandardCharsets.UTF_8)) + "."
        + encode(payload.getBytes(StandardCharsets.UTF_8));

    Signature signature = Signature.getInstance("SHA256withRSA");
    signature.initSign(signer.getPrivate());
    signature.update(signingInput.getBytes(StandardCharsets.US_ASCII));

    return signingInput + "." + encode(signature.sign());
  }

  private static String encode(byte[] bytes) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }
}
