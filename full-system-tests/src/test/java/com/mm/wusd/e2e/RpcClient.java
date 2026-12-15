package com.mm.wusd.e2e;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import java.math.BigInteger;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public class RpcClient {

  private final HttpClient client;

  private final JsonMapper mapper = JsonMapper.builder().build();

  private final AtomicLong requestId = new AtomicLong();

  private final String endpoint;

  public RpcClient(String endpoint) {

    this.endpoint = endpoint;

    this.client = HttpClient.newBuilder()
        .connectTimeout(
            Duration.ofSeconds(3))
        .build();
  }

  public JsonNode call(
      String method,
      Object... params) {

    try {

      var body = mapper.createObjectNode();

      body.put("jsonrpc", "2.0");

      body.put(
          "id",
          requestId.incrementAndGet());

      body.put("method", method);

      body.set(
          "params",
          mapper.valueToTree(params));

      HttpRequest request = HttpRequest.newBuilder(
          URI.create(endpoint))
          .timeout(
              Duration.ofSeconds(15))
          .header(
              "Content-Type",
              "application/json")
          .POST(
              HttpRequest.BodyPublishers
                  .ofString(
                      body.toString()))
          .build();

      HttpResponse<String> response = client.send(
          request,
          HttpResponse.BodyHandlers
              .ofString());

      if (response.statusCode() != 200) {

        throw new IllegalStateException(
            "RPC HTTP status: "
                + response.statusCode());
      }

      JsonNode result = mapper.readTree(
          response.body());

      if (result.has("error")) {

        throw new IllegalStateException(
            "RPC returned error: "
                + result.get("error"));
      }

      return result.get("result");

    } catch (InterruptedException exception) {

      Thread.currentThread().interrupt();

      throw new IllegalStateException(
          "RPC interrupted",
          exception);

    } catch (Exception exception) {

      throw new IllegalStateException(
          "RPC failed: " + method,
          exception);
    }
  }

  public long chainId() {

    return new BigInteger(
        call("eth_chainId")
            .asText()
            .substring(2),
        16).longValueExact();
  }

  public long blockNumber() {

    return new BigInteger(
        call("eth_blockNumber")
            .asText()
            .substring(2),
        16).longValueExact();
  }
}
