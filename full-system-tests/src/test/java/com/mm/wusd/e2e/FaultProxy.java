package com.mm.wusd.e2e;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import java.time.Duration;

public class FaultProxy {

  private final String apiUrl;

  private final HttpClient client = HttpClient.newHttpClient();

  public FaultProxy(String apiUrl) {

    this.apiUrl = apiUrl;
  }

  public void createBesuProxy() {

    request(
        "POST",
        "/proxies",
        """
            {
              "name": "besu-rpc",
              "listen": "0.0.0.0:8666",
              "upstream": "besu:8545",
              "enabled": true
            }
            """);
  }

  public void addResponseLatency(
      long milliseconds) {

    if (milliseconds < 0) {

      throw new IllegalArgumentException(
          "Latency cannot be negative");
    }

    request(
        "POST",
        "/proxies/besu-rpc/toxics",
        """
            {
              "name": "rpc-latency",
              "type": "latency",
              "stream": "downstream",
              "toxicity": 1.0,
              "attributes": {
                "latency": %d,
                "jitter": 0
              }
            }
            """.formatted(milliseconds));
  }

  public void removeLatency() {

    request(
        "DELETE",
        "/proxies/besu-rpc/toxics/rpc-latency",
        null);
  }

  public void setEnabled(boolean enabled) {

    request(
        "POST",
        "/proxies/besu-rpc",
        """
            {
              "enabled": %s
            }
            """.formatted(enabled));
  }

  private void request(
      String method,
      String path,
      String body) {

    try {

      HttpRequest.BodyPublisher publisher = body == null
          ? HttpRequest.BodyPublishers
              .noBody()
          : HttpRequest.BodyPublishers
              .ofString(body);

      HttpRequest request = HttpRequest.newBuilder(
          URI.create(apiUrl + path))
          .timeout(
              Duration.ofSeconds(10))
          .header(
              "Content-Type",
              "application/json")
          .method(method, publisher)
          .build();

      HttpResponse<String> response = client.send(
          request,
          HttpResponse.BodyHandlers
              .ofString());

      if (response.statusCode() < 200
          || response.statusCode() >= 300) {

        throw new IllegalStateException(
            "Proxy API failure: "
                + response.statusCode()
                + " "
                + response.body());
      }

    } catch (InterruptedException exception) {

      Thread.currentThread().interrupt();

      throw new IllegalStateException(
          "Proxy operation interrupted",
          exception);

    } catch (Exception exception) {

      throw new IllegalStateException(
          "Proxy operation failed",
          exception);
    }
  }
}
