package com.mm.wusd.bridge.burn;

import com.mm.wusd.bridge.besu.BesuRpcClient;
import org.web3j.crypto.Hash;
import org.web3j.utils.Numeric;
import tools.jackson.databind.JsonNode;

import java.math.BigInteger;
import java.util.Locale;

public final class BurnEventCodec {

  private BurnEventCodec() {}

  public static final String TOPIC0 = Hash.sha3String(
    "BurnRequested(bytes32,address,bytes32,uint256)");

  public static final String FUNCTION_SELECTOR = Hash.sha3String(
    "requestBurn(bytes32,bytes32,uint256)").substring(0, 10);

  public static BurnEvent decode(
    long chainId, String expectedContract,
    JsonNode log
  ) {

    if (!log.path("address").asString().equalsIgnoreCase(expectedContract)) {
      throw new IllegalArgumentException("Wrong burn event contract");
    }

    JsonNode topics = log.path("topics");

    if (!topics.isArray() || topics.size() != 4) {
      throw new IllegalArgumentException("Invalid BurnRequested topics");
    }

    if (!TOPIC0.equalsIgnoreCase(topics.get(0).asString())) {
      throw new IllegalArgumentException("Wrong burn event signature");
    }

    String burnId = bytes32(topics.get(1).asString());

    String wallet = indexedAddress(topics.get(2).asString());

    String payoutReference = bytes32(topics.get(3).asString());

    String data = bytes32(log.path("data").asString());

    BigInteger amount = new BigInteger(data.substring(2), 16);

    if (amount.signum() <= 0) {
      throw new IllegalArgumentException("Invalid burn amount");
    }

    return new BurnEvent(
      chainId, lower(expectedContract),
      quantity(log, "blockNumber").longValueExact(),
      lower(log.path("blockHash").asString()),
      lower(log.path("transactionHash").asString()),
      quantity(log, "logIndex").longValueExact(), burnId, wallet,
      payoutReference, amount
    );
  }

  public static void verifyCalldata(BurnEvent burn, JsonNode transaction) {

    if (!transaction.path("from").asString().equalsIgnoreCase(burn.wallet())) {
      throw new IllegalStateException("Burn transaction sender mismatch");
    }

    if (!transaction.path("to").asString().equalsIgnoreCase(burn.contract())) {
      throw new IllegalStateException("Burn transaction destination mismatch");
    }

    if (BesuRpcClient.hexQuantity(
      transaction.path("value").asString()).signum() != 0) {
      throw new IllegalStateException("Unexpected native ETH transfer");
    }

    String expected = FUNCTION_SELECTOR + burn.burnId().substring(
      2) + burn.payoutReference().substring(
      2) + Numeric.toHexStringNoPrefixZeroPadded(burn.amountUnits(), 64);

    if (!transaction.path("input").asString().equalsIgnoreCase(expected)) {
      throw new IllegalStateException("Burn calldata mismatch");
    }
  }

  private static BigInteger quantity(JsonNode object, String field) {

    return BesuRpcClient.hexQuantity(object.path(field).asString());
  }

  private static String bytes32(String hex) {

    if (hex == null || !hex.matches("0[xX][0-9a-fA-F]{64}")) {
      throw new IllegalArgumentException("Expected 32-byte hex value");
    }

    return lower(hex);
  }

  private static String indexedAddress(String topic) {

    String word = bytes32(topic);

    if (!word.substring(2, 26).equals("0".repeat(24))) {
      throw new IllegalArgumentException("Invalid indexed address padding");
    }

    return "0x" + word.substring(26);
  }

  private static String lower(String value) {
    return value.toLowerCase(Locale.ROOT);
  }
}
