package com.mm.wusd.bridge.besu;

import org.junit.jupiter.api.Test;
import org.web3j.utils.Numeric;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WusdMintEventDecoderTest {

  private final JsonMapper mapper = JsonMapper.builder().build();

  @Test
  void decodesExactMintEvent() {

    String contract = "0x2222222222222222222222222222222222222222";

    String recipient = "0x1111111111111111111111111111111111111111";

    String key = WusdAbi.depositKey("DEP-1001");

    String indexedAddress = "0x" + "0".repeat(24) + recipient.substring(2);

    String encodedAmount = "0x" + Numeric.toHexStringNoPrefixZeroPadded(
      BigInteger.valueOf(250_500_000), 64);

    String json = """
      {
        "address": "%s",
        "topics": [
          "%s",
          "%s",
          "%s"
        ],
        "data": "%s",
        "logIndex": "0x1"
      }
      """.formatted(
      contract, WusdMintEventDecoder.TOPIC0, key, indexedAddress,
      encodedAmount
    );

    var event = WusdMintEventDecoder.decode(mapper.readTree(json));

    assertEquals(key, event.depositKey());
    assertEquals(recipient, event.recipient());
    assertEquals(BigInteger.valueOf(250_500_000), event.amount());
    assertEquals(1L, event.logIndex());
  }
}