package com.mm.wusd.bridge.besu;

import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.math.BigInteger;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class WusdMintVerifier {

  private final BesuRpcClient rpc;

  public WusdMintVerifier(BesuRpcClient rpc) {
    this.rpc = rpc;
  }

  public VerifiedMint verify(ExpectedMint expected) {

    require(rpc.chainId() == expected.chainId(), "Wrong blockchain chain ID");

    JsonNode transaction = rpc.transactionByHash(expected.transactionHash());

    require(!transaction.isNull(), "Transaction not visible");

    requireHex(
      transaction.path("hash").asText(), expected.transactionHash(),
      "Transaction hash"
    );

    requireHex(
      transaction.path("from").asText(), expected.signer(),
      "Transaction signer"
    );

    requireHex(
      transaction.path("to").asText(), expected.contract(),
      "Transaction destination"
    );

    BigInteger nonce = BesuRpcClient.hexQuantity(
      transaction.path("nonce").asText());

    require(nonce.equals(expected.nonce()), "Transaction nonce mismatch");

    BigInteger transferredWei = BesuRpcClient.hexQuantity(
      transaction.path("value").asText());

    require(transferredWei.signum() == 0, "Unexpected ETH transfer value");

    String expectedCall = WusdAbi.encodeMint(
      expected.depositKey(), expected.recipient(), expected.amountUnits());

    requireHex(
      transaction.path("input").asText(), expectedCall, "Mint calldata");

    JsonNode receipt = rpc.receipt(expected.transactionHash());

    require(!receipt.isNull(), "Receipt not available");

    requireHex(
      receipt.path("transactionHash").asText(), expected.transactionHash(),
      "Receipt transaction hash"
    );

    requireHex(
      receipt.path("to").asText(), expected.contract(), "Receipt contract");

    require(
      "0x1".equals(receipt.path("status").asText()),
      "Transaction execution did not succeed"
    );

    String blockNumberHex = receipt.path("blockNumber").asText();

    String blockHash = receipt.path("blockHash").asText();

    JsonNode canonicalBlock = rpc.blockByNumber(blockNumberHex);

    require(!canonicalBlock.isNull(), "Canonical block not available");

    requireHex(
      canonicalBlock.path("hash").asText(), blockHash, "Canonical block hash");

    WusdMintEventDecoder.MintEvent matched = null;

    for (JsonNode log : receipt.path("logs")) {

      if (!log.path("address").asText().equalsIgnoreCase(expected.contract())) {
        continue;
      }

      JsonNode topics = log.path("topics");

      if (!topics.isArray() || topics.isEmpty() || !WusdMintEventDecoder.TOPIC0.equalsIgnoreCase(
        topics.get(0).asText())) {
        continue;
      }

      var event = WusdMintEventDecoder.decode(log);

      require(matched == null, "Multiple MintSettled events found");

      requireHex(event.contract(), expected.contract(), "Event contract");

      requireHex(
        event.depositKey(), expected.depositKey(), "Event deposit key");

      requireHex(event.recipient(), expected.recipient(), "Event recipient");

      require(
        event.amount().equals(expected.amountUnits()), "Event amount mismatch");

      matched = event;
    }

    require(matched != null, "Expected MintSettled event missing");

    String recordCall = WusdAbi.encodeMintRecord(expected.depositKey());

    JsonNode result = rpc.call(
      "eth_call",
      List.of(Map.of("to", expected.contract(), "data", recordCall), "latest")
    );

    var record = WusdAbi.decodeMintRecord(result.asText());

    require(record.processed(), "Contract does not show deposit as processed");

    requireHex(
      record.recipient(), expected.recipient(), "Contract record recipient");

    require(
      record.amount().equals(expected.amountUnits()), "Contract record amount");

    return new VerifiedMint(
      expected.outboxId(), expected.chainId(),
      expected.transactionHash().toLowerCase(Locale.ROOT),
      blockHash.toLowerCase(Locale.ROOT),
      BesuRpcClient.hexQuantity(blockNumberHex).longValueExact(),
      matched.logIndex(), expected.contract().toLowerCase(Locale.ROOT),
      expected.depositKey().toLowerCase(Locale.ROOT),
      expected.recipient().toLowerCase(Locale.ROOT), expected.amountUnits()
    );
  }

  private static void require(boolean condition, String message) {

    if (!condition) {
      throw new IllegalStateException(message);
    }
  }

  private static void requireHex(String actual, String expected, String field) {
    require(
      actual != null && actual.equalsIgnoreCase(expected), field + " mismatch");
  }
}
