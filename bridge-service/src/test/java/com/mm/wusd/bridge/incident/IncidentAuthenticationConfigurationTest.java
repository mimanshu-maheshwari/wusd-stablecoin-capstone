package com.mm.wusd.bridge.incident;

import static com.mm.wusd.bridge.incident.IncidentModel.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.Map;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.BeanCreationException;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.core.env.MapPropertySource;
import org.springframework.web.server.ResponseStatusException;

class IncidentAuthenticationConfigurationTest {

  private static final String MAKER_TOKEN = "local-dev-incident-maker-token-0123456789";

  private static final String CHECKER_TOKEN = "local-dev-incident-checker-token-0123456789";

  private static final String EXECUTOR_TOKEN = "local-dev-incident-executor-token-0123456789";

  private static final String VERIFIER_TOKEN = "local-dev-incident-verifier-token-0123456789";

  @Test
  void disabledFeatureDoesNotRequireCredentials() {

    try (var context = createContext(
        Map.of(
            "wusd.incident.enabled",
            "false"))) {

      context.refresh();

      assertTrue(
          context.getBeansOfType(
              IncidentAuthentication.class).isEmpty());
    }
  }

  @Test
  void enabledFeatureCreatesAuthenticationBean() {

    try (var context = createContext(
        validProperties())) {

      context.refresh();

      IncidentAuthentication authentication = context.getBean(
          IncidentAuthentication.class);

      assertNotNull(authentication);

      Actor actor = authentication.authenticate(
          "Bearer " + MAKER_TOKEN);

      assertEquals(
          "maker-dev",
          actor.id());

      assertEquals(
          Role.MAKER,
          actor.role());
    }
  }

  @Test
  void enabledFeatureWithoutCredentialsFailsStartup() {

    try (var context = createContext(
        Map.of(
            "wusd.incident.enabled",
            "true"))) {

      assertThrows(
          BeanCreationException.class,
          context::refresh);
    }
  }

  @Test
  void duplicateCredentialsFailStartup() {

    var properties = new java.util.HashMap<>(
        validProperties());

    properties.put(
        "wusd.incident.checker-token",
        MAKER_TOKEN);

    try (var context = createContext(properties)) {

      assertThrows(
          BeanCreationException.class,
          context::refresh);
    }
  }

  @Test
  void invalidCredentialsAreRejected() {

    try (var context = createContext(
        validProperties())) {

      context.refresh();

      IncidentAuthentication authentication = context.getBean(
          IncidentAuthentication.class);

      ResponseStatusException exception = assertThrows(
          ResponseStatusException.class,
          () -> authentication.authenticate(
              "Bearer invalid-token"));

      assertEquals(
          401,
          exception.getStatusCode().value());
    }
  }

  @Test
  void credentialsMapToDistinctRoles() {

    try (var context = createContext(
        validProperties())) {

      context.refresh();

      IncidentAuthentication authentication = context.getBean(
          IncidentAuthentication.class);

      assertEquals(
          Role.MAKER,

          authentication.authenticate(
              "Bearer " + MAKER_TOKEN).role());

      assertEquals(
          Role.CHECKER,

          authentication.authenticate(
              "Bearer " + CHECKER_TOKEN).role());

      assertEquals(
          Role.EXECUTOR,

          authentication.authenticate(
              "Bearer " + EXECUTOR_TOKEN).role());

      assertEquals(
          Role.VERIFIER,

          authentication.authenticate(
              "Bearer " + VERIFIER_TOKEN).role());
    }
  }

  private AnnotationConfigApplicationContext createContext(
      Map<String, Object> properties) {

    var context = new AnnotationConfigApplicationContext();

    context.getEnvironment()
        .getPropertySources()
        .remove("systemEnvironment");

    context.getEnvironment()
        .getPropertySources()
        .remove("systemProperties");

    context.getEnvironment()
        .getPropertySources()
        .addFirst(
            new MapPropertySource(
                "incident-test-properties",
                properties));

    context.registerBean(
        PropertySourcesPlaceholderConfigurer.class);

    context.register(
        IncidentAuthentication.class);

    return context;
  }

  private Map<String, Object> validProperties() {

    return Map.of(
        "wusd.incident.enabled",
        "true",

        "wusd.incident.maker-token",
        MAKER_TOKEN,

        "wusd.incident.checker-token",
        CHECKER_TOKEN,

        "wusd.incident.executor-token",
        EXECUTOR_TOKEN,

        "wusd.incident.verifier-token",
        VERIFIER_TOKEN);
  }
}
