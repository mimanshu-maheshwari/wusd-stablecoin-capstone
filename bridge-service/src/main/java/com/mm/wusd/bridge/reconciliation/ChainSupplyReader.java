package com.mm.wusd.bridge.reconciliation;

import com.mm.wusd.bridge.besu.BesuRpcClient;
import org.springframework.stereotype.Service;
import org.web3j.crypto.Hash;
import tools.jackson.databind.JsonNode;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;

import static com.mm.wusd.bridge.reconciliation.ReconciliationModels.ChainSnapshot;
import static com.mm.wusd.bridge.reconciliation.ReconciliationModels.Scope;

@Service
public class ChainSupplyReader {

  private final BesuRpcClient rpc;

  public ChainSupplyReader(BesuRpcClient rpc) {
    this.rpc = rpc;
  }

  public ChainSnapshot read(Scope scope, long checkpoint, String expectedHash) {

    if (checkpoint < 0) {
      throw new IllegalArgumentException("Checkpoint must not be negative");
    }

    if (expectedHash == null || !expectedHash.matches("0[xX][0-9a-fA-F]{64}")) {
      throw new IllegalArgumentException("Missing trusted checkpoint hash");
    }

    if (rpc.chainId() != scope.chainId()) {
      throw new IllegalStateException("Connected to wrong Besu chain");
    }

    String blockTag = "0x" + Long.toHexString(checkpoint);

    JsonNode before = rpc.blockByNumber(blockTag);

    if (before.isNull()) {
      throw new IllegalStateException("Checkpoint block unavailable");
    }

    String blockHash = before.path("hash").asString();

    requireSame(blockHash, expectedHash, "Stored canonical checkpoint");

    String selector = Hash.sha3String("totalSupply()").substring(0, 10);

    JsonNode response = rpc.call(
      "eth_call",
      List.of(Map.of("to", scope.contract(), "data", selector), blockTag)
    );

    String encoded = response.asString();

    if (encoded == null || !encoded.matches("0[xX][0-9a-fA-F]{64}")) {
      throw new IllegalStateException("Invalid totalSupply response");
    }

    BigInteger totalSupply = new BigInteger(encoded.substring(2), 16);

    JsonNode after = rpc.blockByNumber(blockTag);

    if (after.isNull()) {
      throw new IllegalStateException("Checkpoint disappeared");
    }

    requireSame(
      after.path("hash").asString(), blockHash,
      "Canonical block changed during read"
    );

    return new ChainSnapshot(checkpoint, blockHash, totalSupply);
  }

  private static void requireSame(
    String actual, String expected, String context) {

    if (actual == null || !actual.equalsIgnoreCase(expected)) {

      throw new IllegalStateException(context + " mismatch");
    }
  }
}

