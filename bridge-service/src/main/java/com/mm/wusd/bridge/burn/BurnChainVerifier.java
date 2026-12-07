package com.mm.wusd.bridge.burn;

import com.mm.wusd.bridge.besu.BesuRpcClient;
import org.springframework.stereotype.Service;
import org.web3j.crypto.Hash;
import org.web3j.utils.Numeric;
import tools.jackson.databind.JsonNode;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;

@Service
public class BurnChainVerifier {

  private final BesuRpcClient rpc;

  public BurnChainVerifier(BesuRpcClient rpc) {
    this.rpc = rpc;
  }

  public void verify(BurnEvent expected) {
    require(rpc.chainId() == expected.chainId(), "Wrong chain ID");

    String blockTag = "0x" + Long.toHexString(expected.blockNumber());
    JsonNode block = rpc.blockByNumber(blockTag);
    require(!block.isNull(), "Canonical block unavailable");

    requireSame(
      block.path("hash").asString(), expected.blockHash(),
      "Canonical block hash"
    );

    JsonNode transaction = rpc.transactionByHash(expected.transactionHash());
    require(!transaction.isNull(), "Burn transaction unavailable");

    requireSame(
      transaction.path("hash").asString(), expected.transactionHash(),
      "Transaction hash"
    );

    requireSame(
      transaction.path("blockHash").asString(), expected.blockHash(),
      "Transaction block"
    );

    BurnEventCodec.verifyCalldata(expected, transaction);

    JsonNode receipt = rpc.receipt(expected.transactionHash());

    require(!receipt.isNull(), "Burn receipt unavailable");

    requireSame(
      receipt.path("transactionHash").asString(), expected.transactionHash(),
      "Receipt transaction hash"
    );

    requireSame(
      receipt.path("blockHash").asString(), expected.blockHash(),
      "Receipt block"
    );

    require(
      "0x1".equals(receipt.path("status").asString()),
      "Burn transaction did not succeed"
    );

    boolean matched = false;

    for (JsonNode log : receipt.path("logs")) {

      if (!log.path("address").asString().equalsIgnoreCase(expected.contract())) {
        continue;
      }

      JsonNode topics = log.path("topics");

      if (!topics.isArray() || topics.size() != 4 || !BurnEventCodec.TOPIC0.equalsIgnoreCase(
        topics.get(0).asString())) {
        continue;
      }

      BurnEvent decoded = BurnEventCodec.decode(
        expected.chainId(), expected.contract(), log);

      if (decoded.logIndex() != expected.logIndex()) {
        continue;
      }

      require(!matched, "Duplicate matching event log");

      require(sameEvent(expected, decoded), "Burn event payload mismatch");

      matched = true;
    }

    require(matched, "BurnRequested log not in receipt");

    verifyContractRecord(expected, blockTag);
  }

  private void verifyContractRecord(BurnEvent burn, String blockTag) {

    String selector = Hash.sha3String("burnRecord(bytes32)").substring(0, 10);

    String calldata = selector + burn.burnId().substring(2);

    JsonNode result = rpc.call(
      "eth_call",
      List.of(Map.of("to", burn.contract(), "data", calldata), blockTag)
    );

    String encoded = result.asString();

    if (encoded == null || !encoded.matches("0[xX][0-9a-fA-F]{256}")) {
      throw new IllegalStateException("Invalid burnRecord response");
    }

    byte[] data = Numeric.hexStringToByteArray(encoded);

    BigInteger accountWord = word(data, 0);
    BigInteger referenceWord = word(data, 1);
    BigInteger amountWord = word(data, 2);
    BigInteger processedWord = word(data, 3);

    String account = "0x" + Numeric.toHexStringNoPrefixZeroPadded(
      accountWord, 40);

    String payoutReference = "0x" + Numeric.toHexStringNoPrefixZeroPadded(
      referenceWord, 64);

    requireSame(account, burn.wallet(), "Contract burn wallet");

    requireSame(
      payoutReference, burn.payoutReference(), "Contract payout reference");

    require(
      amountWord.equals(burn.amountUnits()), "Contract burn amount mismatch");

    require(
      BigInteger.ONE.equals(processedWord), "Contract burn not processed");
  }

  private static BigInteger word(byte[] bytes, int index) {

    return new BigInteger(
      1, java.util.Arrays.copyOfRange(
      bytes, index * 32,
      (index + 1) * 32
    )
    );
  }

  private static boolean sameEvent(BurnEvent a, BurnEvent b) {

    return a.chainId() == b.chainId() && a.blockNumber() == b.blockNumber() && a.logIndex() == b.logIndex() && a.amountUnits().equals(
      b.amountUnits()) && a.contract().equalsIgnoreCase(
      b.contract()) && a.blockHash().equalsIgnoreCase(
      b.blockHash()) && a.transactionHash().equalsIgnoreCase(
      b.transactionHash()) && a.burnId().equalsIgnoreCase(
      b.burnId()) && a.wallet().equalsIgnoreCase(
      b.wallet()) && a.payoutReference().equalsIgnoreCase(b.payoutReference());
  }

  private static void requireSame(
    String actual, String expected, String field) {

    require(
      actual != null && actual.equalsIgnoreCase(expected), field + " mismatch");
  }

  private static void require(boolean condition, String message) {

    if (!condition) {
      throw new IllegalStateException(message);
    }
  }
}
