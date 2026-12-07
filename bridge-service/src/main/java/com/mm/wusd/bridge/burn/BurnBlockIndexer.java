package com.mm.wusd.bridge.burn;

import com.mm.wusd.bridge.besu.BesuRpcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Service
public class BurnBlockIndexer {

  private final BesuRpcClient rpc;
  private final BurnRepository repository;
  private final BurnChainVerifier verifier;

  public BurnBlockIndexer(
    BesuRpcClient rpc, BurnRepository repository, BurnChainVerifier verifier) {

    this.rpc = rpc;
    this.repository = repository;
    this.verifier = verifier;
  }

  public String scanOne(
    long chainId, String contract, String workerId, int safetyDepth) {

    if (safetyDepth < 0) {
      throw new IllegalArgumentException("Negative safety depth");
    }

    if (rpc.chainId() != chainId) {
      throw new IllegalStateException("Connected to wrong chain");
    }

    var claim = repository.claim(
      chainId, contract, workerId, Duration.ofSeconds(60));

    if (claim == null) {
      return "NO_AVAILABLE_CURSOR";
    }

    if (claim.nextBlock() > 0) {

      String previousHash = repository.storedBlockHash(
        chainId,
        contract,
        claim.nextBlock() - 1
      );

      if (previousHash != null) {

        String previousTag =
          "0x" + Long.toHexString(
            claim.nextBlock() - 1
          );

        JsonNode previousCanonical =
          rpc.blockByNumber(previousTag);

        if (previousCanonical.isNull()
            || !previousCanonical.path("hash")
                                 .asString()
                                 .equalsIgnoreCase(previousHash)) {

          repository.halt(
            chainId,
            contract,
            "PREVIOUS_CANONICAL_BLOCK_CHANGED"
          );

          return "HALTED";
        }
      }
    }

    long head = BesuRpcClient.hexQuantity(
      rpc.call("eth_blockNumber", List.of()).asString()).longValueExact();

    if (claim.nextBlock() > head - safetyDepth) {
      repository.release(claim);
      return "WAIT_FOR_CHAIN";
    }

    String tag = "0x" + Long.toHexString(claim.nextBlock());

    try {
      JsonNode block = rpc.blockByNumber(tag);

      if (block.isNull()) {
        throw new IllegalStateException("Canonical block not found");
      }

      String hash = block.path("hash").asString();
      String parent = block.path("parentHash").asString();

      JsonNode logs = rpc.call(
        "eth_getLogs",
        List.of(
          Map.of(
            "fromBlock", tag,
            "toBlock", tag,
            "address", contract,
            "topics", List.of(BurnEventCodec.TOPIC0)
          ))
      );

      if (!logs.isArray()) {
        throw new IllegalStateException("Invalid eth_getLogs result");
      }

      List<BurnEvent> burns = new ArrayList<>();
      for (JsonNode log : logs) {
        BurnEvent burn = BurnEventCodec.decode(chainId, contract, log);
        if (burn.blockNumber() != claim.nextBlock() || !burn.blockHash().equalsIgnoreCase(
          hash)) {
          throw new IllegalStateException("Log belongs to another block");
        }
        verifier.verify(burn);
        burns.add(burn);
      }

      // Detect changes between initial read
      // and the end of event verification.
      JsonNode latest = rpc.blockByNumber(tag);

      if (latest.isNull()
          || !latest.path("hash").asString().equalsIgnoreCase(hash)) {
        repository.halt(chainId, contract, "CANONICAL_BLOCK_CHANGED");
        return "HALTED";
      }

      repository.commitBlock(
        claim,
        new BurnRepository.ScannedBlock(claim.nextBlock(), hash, parent),
        burns
      );
      return "BLOCK_COMMITTED";

    } catch (RuntimeException ex) {
      if ("BLOCK_PARENT_MISMATCH".equals(ex.getMessage())) {
        repository.halt(chainId, contract, "BLOCK_PARENT_MISMATCH");
        return "HALTED";
      }
      throw ex;
    }
  }
}
