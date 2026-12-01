package com.mm.wusd.bridge.besu;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LiveWusdMintIntegrationTest {

  private static BigInteger parseNonce(String raw) {

    if (raw == null || raw.isBlank()) {
      throw new IllegalArgumentException("WUSD_LIVE_NONCE is missing");
    }

    String value = raw.trim();
    if (value.startsWith("0x") || value.startsWith("0X")) {
      return new BigInteger(value.substring(2), 16);
    }

    return new BigInteger(value, 10);
  }

 // TODO: add env values

//  @Test
//  @EnabledIfEnvironmentVariable(
//    named = "WUSD_RUN_LIVE_MINT_TEST", matches = "true"
//  )
//  void verifiesRealQbftMintTransaction() {
//
//    String rpcUrl = System.getenv("WUSD_BESU_RPC_URL");
//
//    BesuRpcClient rpc = new BesuRpcClient(rpcUrl, JsonMapper.builder().build());
//
//    WusdMintVerifier verifier = new WusdMintVerifier(rpc);
//
//    ExpectedMint expected = new ExpectedMint(
//      0L, 1337L, System.getenv("WUSD_LIVE_TX_HASH"),
//      System.getenv("WUSD_LIVE_SIGNER"),
//      parseNonce(System.getenv("WUSD_LIVE_NONCE")),
//      System.getenv("WUSD_LIVE_CONTRACT"),
//      WusdAbi.depositKey(System.getenv("WUSD_LIVE_DEPOSIT_ID")),
//      System.getenv("WUSD_LIVE_RECIPIENT"),
//      new BigInteger(System.getenv("WUSD_LIVE_AMOUNT_UNITS"))
//    );
//
//    VerifiedMint verified = verifier.verify(expected);
//
//    assertEquals(expected.depositKey(), verified.depositKey());
//
//    assertEquals(expected.recipient().toLowerCase(), verified.recipient());
//
//    assertEquals(expected.amountUnits(), verified.amountUnits());
//  }
}
