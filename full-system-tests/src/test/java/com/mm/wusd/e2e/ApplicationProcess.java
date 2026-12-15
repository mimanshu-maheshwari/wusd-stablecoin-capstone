package com.mm.wusd.e2e;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

public class ApplicationProcess
    implements AutoCloseable {

  private final Process process;

  private final Path logFile;

  private ApplicationProcess(
      Process process,
      Path logFile) {

    this.process = process;

    this.logFile = logFile;
  }

  public static ApplicationProcess start(
      Path jar,
      Map<String, String> variables,
      Path logFile,
      String... arguments) {

    if (!Files.isRegularFile(jar)) {

      throw new IllegalArgumentException("Application JAR is missing: " + jar);
    }

    try {

      Files.createDirectories(logFile.toAbsolutePath().getParent());

      String java = Path.of(
          System.getProperty("java.home"),
          "bin",
          "java")
          .toString();

      var command = new ArrayList<String>();

      command.add(java);

      command.add("-jar");

      command.add(
          jar.toAbsolutePath().toString());

      command.addAll(
          List.of(arguments));

      ProcessBuilder builder = new ProcessBuilder(command);

      builder.environment()
          .putAll(variables);

      builder.redirectErrorStream(true);

      builder.redirectOutput(
          logFile.toFile());

      return new ApplicationProcess(
          builder.start(),
          logFile);

    } catch (IOException exception) {

      throw new IllegalStateException(
          "Cannot start application",
          exception);
    }
  }

  public void awaitHealthy(
      String baseUrl,
      Duration timeout) {

    HttpClient client = HttpClient.newBuilder()
        .connectTimeout(
            Duration.ofSeconds(2))
        .build();

    Eventually.await(
        "application health: " + baseUrl,
        timeout,
        () -> {

          if (!process.isAlive()) {

            throw new IllegalStateException(
                "Application exited. Log: "
                    + logFile);
          }

          try {

            HttpRequest request = HttpRequest.newBuilder(
                URI.create(
                    baseUrl
                        + "/actuator/health"))
                .timeout(
                    Duration.ofSeconds(3))
                .GET()
                .build();

            var response = client.send(
                request,
                HttpResponse.BodyHandlers
                    .ofString());

            return response.statusCode() == 200;

          } catch (
              IOException
              | InterruptedException exception) {

            if (exception instanceof InterruptedException) {

              Thread.currentThread()
                  .interrupt();
            }

            return false;
          }
        });
  }

  public boolean isAlive() {

    return process.isAlive();
  }

  public Path logFile() {

    return logFile;
  }

  public void crash() {

    process.destroyForcibly();

    try {

      process.waitFor(
          10,
          TimeUnit.SECONDS);

    } catch (InterruptedException exception) {

      Thread.currentThread().interrupt();
    }
  }

  @Override
  public void close() {

    process.destroy();

    try {

      if (!process.waitFor(
          15,
          TimeUnit.SECONDS)) {

        process.destroyForcibly();
      }

    } catch (InterruptedException exception) {

      Thread.currentThread().interrupt();

      process.destroyForcibly();
    }
  }
}
