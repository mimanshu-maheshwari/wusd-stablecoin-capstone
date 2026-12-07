package com.mm.wusd.bridge.besu;

import org.web3j.abi.EventEncoder;
import org.web3j.abi.FunctionReturnDecoder;
import org.web3j.abi.TypeReference;
import org.web3j.abi.Utils;
import org.web3j.abi.datatypes.Address;
import org.web3j.abi.datatypes.Event;
import org.web3j.abi.datatypes.Type;
import org.web3j.abi.datatypes.generated.Bytes32;
import org.web3j.abi.datatypes.generated.Uint256;
import org.web3j.utils.Numeric;
import tools.jackson.databind.JsonNode;

import java.math.BigInteger;
import java.util.List;
import java.util.Locale;

public final class WusdMintEventDecoder {

  private WusdMintEventDecoder() {}

  private static final Event EVENT = new Event(
    "MintSettled", List.of(
    new TypeReference<Bytes32>(true) {}, new TypeReference<Address>(true) {},
    new TypeReference<Uint256>() {}
  )
  );

  public static final String TOPIC0 = EventEncoder.encode(EVENT);

  public static MintEvent decode(JsonNode log) {

    JsonNode topics = log.path("topics");

    if (!topics.isArray() || topics.size() != 3) {
      throw new IllegalArgumentException("Invalid MintSettled topics");
    }

    if (!TOPIC0.equalsIgnoreCase(topics.get(0).asString())) {
      throw new IllegalArgumentException("Wrong event signature");
    }

    String depositKey = topics.get(1).asString().toLowerCase(Locale.ROOT);

    byte[] recipientWord = Numeric.hexStringToByteArray(topics.get(2).asString());

    if (recipientWord.length != 32) {
      throw new IllegalArgumentException("Invalid indexed address");
    }

    for (int i = 0; i < 12; i++) {
      if (recipientWord[i] != 0) {
        throw new IllegalArgumentException("Invalid address padding");
      }
    }

    byte[] addressBytes = java.util.Arrays.copyOfRange(recipientWord, 12, 32);

    String recipient = Numeric.toHexString(addressBytes).toLowerCase(
      Locale.ROOT);

    List<Type> values = FunctionReturnDecoder.decode(
      log.path("data").asString(),
      Utils.convert(List.of(
        new TypeReference<Uint256>() {}
      ))
    );

    if (values.size() != 1) {
      throw new IllegalArgumentException("Invalid MintSettled amount");
    }

    return new MintEvent(
      log.path("address").asString().toLowerCase(Locale.ROOT), depositKey,
      recipient, (BigInteger) values.get(0).getValue(),
      BesuRpcClient.hexQuantity(log.path("logIndex").asString()).longValueExact()
    );
  }

  public record MintEvent(
    String contract, String depositKey, String recipient, BigInteger amount,
    long logIndex
  ) {}
}
