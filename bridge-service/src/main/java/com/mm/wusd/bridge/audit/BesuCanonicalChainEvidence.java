package com.mm.wusd.bridge.audit;

import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.web3j.abi.EventEncoder;
import org.web3j.abi.TypeReference;
import org.web3j.abi.datatypes.Address;
import org.web3j.abi.datatypes.Event;
import org.web3j.abi.datatypes.generated.Bytes32;
import org.web3j.abi.datatypes.generated.Uint256;

import com.mm.wusd.bridge.audit.AuditModel.ChainEntry;
import com.mm.wusd.bridge.audit.AuditModel.ChainSnapshot;
import com.mm.wusd.bridge.audit.AuditModel.Flow;

@Component
@ConditionalOnProperty(prefix = "wusd.audit", name = "enabled", havingValue = "true")
public final class BesuCanonicalChainEvidence implements CanonicalChainEvidence {

  // private static final String MINT_EVENT_SIGNATURE =
  // "MintSettled(bytes32,address,uint256)";
  // private static final String BURN_EVENT_SIGNATURE =
  // "BurnRequested(bytes32,address,bytes32,uint256)";
  //
  // private static final String MINT_TOPIC =
  // Hash.sha3String(MINT_EVENT_SIGNATURE);
  // private static final String BURN_TOPIC =
  // Hash.sha3String(BURN_EVENT_SIGNATURE);

  private static final Event MINT_SETTLED_EVENT = new Event(
      "MintSettled",
      List.of(
          new TypeReference<Bytes32>(true) {
          },
          new TypeReference<Address>(true) {
          },
          new TypeReference<Uint256>() {
          }));

  private static final Event BURN_REQUESTED_EVENT = new Event(
      "BurnRequested",
      List.of(
          new TypeReference<Bytes32>(true) {
          },
          new TypeReference<Address>(true) {
          },
          new TypeReference<Bytes32>(true) {
          },
          new TypeReference<Uint256>() {
          }));

  private static final String MINT_TOPIC = EventEncoder.encode(MINT_SETTLED_EVENT);

  private static final String BURN_TOPIC = EventEncoder.encode(BURN_REQUESTED_EVENT);
  private static final int RANGE_SIZE = 500;

  private final RestClient client;
  private final long expectedChainId;
  private final String contract;
  private final long deploymentBlock;
  private final long safetyDepth;

  public BesuCanonicalChainEvidence(
      @Value("${wusd.audit.besu-rpc-url:}") String rpcUrl,
      @Value("${wusd.audit.chain-id}") long chainId,
      @Value("${wusd.audit.contract}") String contract,
      @Value("${wusd.audit.deployment-block}") long deploymentBlock,
      @Value("${wusd.audit.safety-depth:3}") long safetyDepth) {

    if (rpcUrl == null || rpcUrl.isBlank()) {
      throw new IllegalArgumentException(
          "Besu audit RPC URL required");
    }

    if (chainId <= 0 || deploymentBlock < 0
        || safetyDepth < 0) {
      throw new IllegalArgumentException(
          "Invalid audit chain configuration");
    }

    this.expectedChainId = chainId;
    this.contract = AuditModel.hex(
        contract, 40, "contract");
    this.deploymentBlock = deploymentBlock;
    this.safetyDepth = safetyDepth;

    SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();

    factory.setConnectTimeout(Duration.ofSeconds(2));
    factory.setReadTimeout(Duration.ofSeconds(5));

    this.client = RestClient.builder()
        .baseUrl(rpcUrl)
        .requestFactory(factory)
        .build();
  }

  @Override
  public ChainSnapshot fetchSnapshot(Instant cutoff) {

    long actualChainId = number(
        rpc("eth_chainId", List.of()));

    if (actualChainId != expectedChainId) {
      throw new IllegalStateException(
          "Besu chain identity mismatch");
    }

    long head = number(
        rpc("eth_blockNumber", List.of()));

    long safeHead = head - safetyDepth;

    if (safeHead < deploymentBlock) {
      throw new IllegalStateException(
          "Deployment not yet inside audit coverage");
    }

    Block coverageBlock = block(safeHead);

    if (coverageBlock.time().isBefore(cutoff)) {
      throw new IllegalStateException(
          "Canonical chain has not reached cutoff");
    }

    // Find the highest covered block with timestamp <= cutoff.
    long low = deploymentBlock;
    long high = safeHead;
    long last = deploymentBlock - 1;

    while (low <= high) {
      long middle = low + (high - low) / 2;

      Block candidate = block(middle);

      if (!candidate.time().isAfter(cutoff)) {
        last = middle;
        low = middle + 1;
      } else {
        high = middle - 1;
      }
    }

    if (last < deploymentBlock) {
      throw new IllegalStateException(
          "Audit cutoff precedes deployment");
    }

    Block endBlock = block(last);

    String code = text(
        rpc(
            "eth_getCode",
            List.of(contract, hex(last))));

    if ("0x".equals(code) || code.isBlank()) {
      throw new IllegalStateException(
          "Contract code missing at audit block");
    }

    List<ChainEntry> events = new ArrayList<>();

    // Cache initially observed canonical blocks.
    Map<Long, Block> observedBlocks = new HashMap<>();
    observedBlocks.put(last, endBlock);

    for (long start = deploymentBlock; start <= last; start += RANGE_SIZE) {

      long end = Math.min(
          last, start + RANGE_SIZE - 1);

      Map<String, Object> filter = Map.of(
          "address", contract,
          "fromBlock", hex(start),
          "toBlock", hex(end),
          "topics", List.of(
              List.of(MINT_TOPIC, BURN_TOPIC)));

      Object response = rpc(
          "eth_getLogs",
          List.of(filter));

      if (!(response instanceof List<?> logs)) {
        throw new IllegalStateException(
            "Invalid Besu event response");
      }

      for (Object value : logs) {
        Map<?, ?> log = object(value);

        if (Boolean.TRUE.equals(log.get("removed"))) {
          throw new IllegalStateException(
              "Removed log in audit response");
        }

        long blockNumber = number(
            log.get("blockNumber"));

        if (blockNumber < start
            || blockNumber > end) {
          throw new IllegalStateException(
              "Log outside requested range");
        }

        Block canonical = observedBlocks.get(
            blockNumber);

        if (canonical == null) {
          canonical = block(blockNumber);
          observedBlocks.put(
              blockNumber,
              canonical);
        }

        String logBlockHash = AuditModel.hex(
            text(log.get("blockHash")),
            64,
            "logBlockHash");

        if (!logBlockHash.equals(canonical.hash())) {
          throw new IllegalStateException(
              "Noncanonical Besu event");
        }

        events.add(decode(log, canonical));
      }
    }

    // Detect a changed canonical chain during the scan.
    for (Block observed : observedBlocks.values()) {
      Block current = block(observed.height());

      if (!current.hash().equals(observed.hash())) {
        throw new IllegalStateException(
            "Canonical block changed during audit");
      }
    }

    // Also recheck the cutoff coverage block.
    if (!block(safeHead).hash()
        .equals(coverageBlock.hash())) {
      throw new IllegalStateException(
          "Audit coverage anchor changed");
    }

    return new ChainSnapshot(
        actualChainId,
        contract,
        last,
        endBlock.hash(),
        coverageBlock.time(),
        events);
  }

  private ChainEntry decode(
      Map<?, ?> log,
      Block block) {

    String emitter = AuditModel.hex(
        text(log.get("address")),
        40,
        "log address");

    if (!contract.equals(emitter)) {
      throw new IllegalStateException(
          "Wrong event-emitting contract");
    }

    Object rawTopics = log.get("topics");

    if (!(rawTopics instanceof List<?> topics)
        || topics.isEmpty()) {
      throw new IllegalStateException(
          "Missing event topics");
    }

    String signature = text(topics.get(0))
        .toLowerCase(java.util.Locale.ROOT);

    Flow flow;

    if (signature.equals(MINT_TOPIC)
        && topics.size() == 3) {
      flow = Flow.MINT;
    } else if (signature.equals(BURN_TOPIC)
        && topics.size() == 4) {
      flow = Flow.BURN;
    } else {
      throw new IllegalStateException(
          "Unexpected contract event");
    }

    String eventKey = AuditModel.hex(
        text(topics.get(1)),
        64,
        "event key");

    String walletTopic = AuditModel.hex(
        text(topics.get(2)),
        64,
        "wallet topic");

    // Indexed address is ABI-padded to 32 bytes.
    if (!walletTopic.substring(2, 26)
        .matches("0{24}")) {
      throw new IllegalStateException(
          "Invalid ABI-encoded address");
    }

    String wallet = "0x"
        + walletTopic.substring(26);

    String payoutReference = flow == Flow.BURN
        ? AuditModel.hex(
            text(topics.get(3)),
            64,
            "payoutReference")
        : null;

    String data = AuditModel.hex(
        text(log.get("data")),
        64,
        "event data");

    BigInteger amount = new BigInteger(
        data.substring(2),
        16);

    return new ChainEntry(
        flow,
        eventKey,
        wallet,
        payoutReference,
        amount,
        text(log.get("transactionHash")),
        block.hash(),
        block.height(),
        number(log.get("logIndex")),
        block.time());
  }

  private Block block(long height) {

    Map<?, ?> response = object(
        rpc(
            "eth_getBlockByNumber",
            List.of(hex(height), false)));

    long reportedHeight = number(
        response.get("number"));

    if (reportedHeight != height) {
      throw new IllegalStateException(
          "Unexpected block number");
    }

    return new Block(
        height,
        AuditModel.hex(
            text(response.get("hash")),
            64,
            "block hash"),
        Instant.ofEpochSecond(
            number(response.get("timestamp"))));
  }

  private Object rpc(
      String method,
      List<?> params) {

    Map<String, Object> request = Map.of(
        "jsonrpc", "2.0",
        "id", 1,
        "method", method,
        "params", params);

    Map<?, ?> result = client.post()
        .uri("/")
        .contentType(MediaType.APPLICATION_JSON)
        .body(request)
        .retrieve()
        .body(Map.class);

    if (result == null
        || result.get("error") != null
        || !result.containsKey("result")
        || result.get("result") == null) {
      throw new IllegalStateException(
          "Besu RPC failed: " + method);
    }

    return result.get("result");
  }

  private static Map<?, ?> object(Object value) {

    if (!(value instanceof Map<?, ?> result)) {
      throw new IllegalStateException(
          "Expected JSON object");
    }

    return result;
  }

  private static String text(Object value) {

    if (!(value instanceof String result)) {
      throw new IllegalStateException(
          "Expected JSON string");
    }

    return result;
  }

  private static long number(Object value) {

    String text = text(value);

    if (!text.startsWith("0x")) {
      throw new IllegalStateException(
          "Invalid RPC hex quantity");
    }

    return Long.parseUnsignedLong(
        text.substring(2),
        16);
  }

  private static String hex(long value) {
    return "0x" + Long.toHexString(value);
  }

  private record Block(
      long height,
      String hash,
      Instant time) {
  }
}
