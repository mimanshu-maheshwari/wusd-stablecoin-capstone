package com.mm.wusd.bridge.burn;

import org.junit.jupiter.api.Test;
import org.web3j.utils.Numeric;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BurnEventCodecTest {

  private final JsonMapper mapper = JsonMapper.builder().build();

  private static final String CONTRACT =
    "0x2222222222222222222222222222222222222222";

  private static final String WALLET =
    "0x1111111111111111111111111111111111111111";

  @Test
  void decodesBurnRequestedEvent() {

    String burnId = "0x" + "a".repeat(64);
    String payoutRef = "0x" + "b".repeat(64);
    String blockHash = "0x" + "c".repeat(64);
    String transactionHash = "0x" + "d".repeat(64);

    String walletTopic = "0x" + "0".repeat(24) + WALLET.substring(2);

    String amountWord = "0x" + Numeric.toHexStringNoPrefixZeroPadded(
      BigInteger.valueOf(250_500_000), 64);

    var log = mapper.readTree(
      """
        {
          "address": "%s",
          "blockNumber": "0x19",
          "blockHash": "%s",
          "transactionHash": "%s",
          "logIndex": "0x1",
          "topics": [
            "%s",
            "%s",
            "%s",
            "%s"
          ],
          "data": "%s"
        }
        """.formatted(
        CONTRACT, blockHash, transactionHash, BurnEventCodec.TOPIC0, burnId,
        walletTopic, payoutRef, amountWord
      ));

    BurnEvent result = BurnEventCodec.decode(1337L, CONTRACT, log);

    assertEquals(1337L, result.chainId());
    assertEquals(25L, result.blockNumber());
    assertEquals(1L, result.logIndex());

    assertEquals(burnId, result.burnId());
    assertEquals(WALLET, result.wallet());

    assertEquals(payoutRef, result.payoutReference());

    assertEquals(BigInteger.valueOf(250_500_000), result.amountUnits());
  }

  @Test
  void wrongContractIsRejected() {

    var log = mapper.readTree(
      """
        {
          "address":
            "0x3333333333333333333333333333333333333333",
          "topics": [],
          "data": "0x"
        }
        """);

    assertThrows(
      IllegalArgumentException.class,
      () -> BurnEventCodec.decode(1337L, CONTRACT, log)
    );
  }
}
