package com.mm.wusd.bridge.besu;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.web3j.utils.Numeric;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WusdMintVerifierTest {

  private final JsonMapper mapper = JsonMapper.builder().build();

  private final BesuRpcClient rpc = mock(BesuRpcClient.class);

  private final WusdMintVerifier verifier = new WusdMintVerifier(rpc);

  private static final String CONTRACT =
    "0x2222222222222222222222222222222222222222";

  private static final String RECIPIENT =
    "0x1111111111111111111111111111111111111111";

  private static final String SIGNER =
    "0x3333333333333333333333333333333333333333";

  private static final String TX_HASH = "0x" + "a".repeat(64);

  private static final String BLOCK_HASH = "0x" + "b".repeat(64);

  private final String depositKey = WusdAbi.depositKey("DEP-1001");

  private final BigInteger amount = BigInteger.valueOf(250_500_000);

  private ExpectedMint expected;

  private JsonNode node(String json) {
    return mapper.readTree(json);
  }

  private String abiWord(BigInteger value) {
    return Numeric.toHexStringNoPrefixZeroPadded(value, 64);
  }

  @BeforeEach
  void setup() {

    expected = new ExpectedMint(
      15L, 1337L, TX_HASH, SIGNER, BigInteger.valueOf(42), CONTRACT, depositKey,
      RECIPIENT, amount
    );

    when(rpc.chainId()).thenReturn(1337L);

    when(rpc.transactionByHash(TX_HASH)).thenReturn(node("""
                                                           {
                                                             "hash": "%s",
                                                             "from": "%s",
                                                             "to": "%s",
                                                             "nonce": "0x2a",
                                                             "value": "0x0",
                                                             "input": "%s"
                                                           }
                                                           """.formatted(
      TX_HASH, SIGNER, CONTRACT,
      WusdAbi.encodeMint(depositKey, RECIPIENT, amount)
    )));

    String indexedRecipient = "0x" + "0".repeat(24) + RECIPIENT.substring(2);

    when(rpc.receipt(TX_HASH)).thenReturn(node("""
                                                 {
                                                   "transactionHash": "%s",
                                                   "to": "%s",
                                                   "status": "0x1",
                                                   "blockHash": "%s",
                                                   "blockNumber": "0x19",
                                                   "logs": [{
                                                     "address": "%s",
                                                     "topics": ["%s", "%s", "%s"],
                                                     "data": "0x%s",
                                                     "logIndex": "0x1"
                                                   }]
                                                 }
                                                 """.formatted(
      TX_HASH, CONTRACT, BLOCK_HASH, CONTRACT, WusdMintEventDecoder.TOPIC0,
      depositKey, indexedRecipient, abiWord(amount)
    )));

    when(rpc.blockByNumber("0x19")).thenReturn(node("""
                                                      {"hash":"%s"}
                                                      """.formatted(
      BLOCK_HASH)));

    String recordResult = "0x" + "0".repeat(24) + RECIPIENT.substring(
      2) + abiWord(amount) + abiWord(BigInteger.ONE);

    when(rpc.call(eq("eth_call"), anyList())).thenReturn(
      node("\"" + recordResult + "\""));
  }

  @Test
  void verifiesExactMint() {

    VerifiedMint result = verifier.verify(expected);

    assertEquals(depositKey, result.depositKey());

    assertEquals(RECIPIENT, result.recipient());

    assertEquals(amount, result.amountUnits());

    assertEquals(TX_HASH, result.transactionHash());
  }

  @Test
  void rejectsWrongRecipient() {

    ExpectedMint wrong = new ExpectedMint(
      15L, 1337L, TX_HASH, SIGNER, BigInteger.valueOf(42), CONTRACT, depositKey,
      "0x4444444444444444444444444444444444444444", amount
    );

    assertThrows(IllegalStateException.class, () -> verifier.verify(wrong));
  }

  @Test
  void rejectsWrongAmount() {

    ExpectedMint wrong = new ExpectedMint(
      15L, 1337L, TX_HASH, SIGNER, BigInteger.valueOf(42), CONTRACT, depositKey,
      RECIPIENT, BigInteger.valueOf(999_000_000)
    );

    assertThrows(IllegalStateException.class, () -> verifier.verify(wrong));
  }

  @Test
  void rejectsRevertedReceipt() {

    when(rpc.receipt(TX_HASH)).thenReturn(node(
      """
        {
          "transactionHash": "%s",
          "to": "%s",
          "status": "0x0",
          "blockHash": "%s",
          "blockNumber": "0x19",
          "logs": []
        }
        """.formatted(
        TX_HASH, CONTRACT, BLOCK_HASH)));

    assertThrows(IllegalStateException.class, () -> verifier.verify(expected));
  }

  @Test
  void rejectsNoncanonicalReceiptBlock() {

    when(rpc.blockByNumber("0x19"))
      .thenReturn(node(
        """
          {"hash":"0x%s"}
          """.formatted("c".repeat(64))));

    assertThrows(IllegalStateException.class, () -> verifier.verify(expected));
  }

  @Test
  void rejectsWrongChain() {

    when(rpc.chainId()).thenReturn(1L);

    assertThrows(IllegalStateException.class, () -> verifier.verify(expected));
  }
}

