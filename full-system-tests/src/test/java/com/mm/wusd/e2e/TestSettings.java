package com.mm.wusd.e2e;

import java.io.InputStream;
import java.util.Map;
import java.util.Objects;

import org.yaml.snakeyaml.Yaml;

public final class TestSettings {

  private final Map<?, ?> root;

  public TestSettings() {
    try (InputStream input = TestSettings.class.getResourceAsStream("/application.yaml")) {

      Objects.requireNonNull(
          input,
          "application.yaml is missing");

      Object loaded = new Yaml().load(input);

      if (!(loaded instanceof Map<?, ?> map)) {

        throw new IllegalStateException(
            "Invalid test configuration");
      }

      this.root = map;

    } catch (Exception exception) {

      throw new IllegalStateException(
          "Cannot load test configuration",
          exception);
    }
  }

  public String string(String path) {

    Object current = root;

    for (String part : path.split("\\.")) {

      if (!(current instanceof Map<?, ?> map)) {

        throw new IllegalArgumentException(
            "Missing property: " + path);
      }

      current = map.get(part);
    }

    if (current == null) {

      throw new IllegalArgumentException(
          "Missing property: " + path);
    }

    return resolve(current.toString());
  }

  public int integer(String path) {

    return Integer.parseInt(
        string(path));
  }

  private String resolve(String value) {

    if (!value.startsWith("${")
        || !value.endsWith("}")) {

      return value;
    }

    String expression = value.substring(
        2,
        value.length() - 1);

    int separator = expression.indexOf(':');

    if (separator < 0) {

      return Objects.requireNonNull(
          System.getenv(expression),
          "Missing variable: " + expression);
    }

    String variable = expression.substring(
        0,
        separator);

    String defaultValue = expression.substring(
        separator + 1);

    return System.getenv()
        .getOrDefault(
            variable,
            defaultValue);
  }
}
