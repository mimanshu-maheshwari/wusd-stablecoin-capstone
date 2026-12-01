package com.mm.wusd.bridge.besu;

import org.junit.jupiter.api.Test;

import java.math.BigInteger;

import static org.junit.jupiter.api.Assertions.*;

class WusdAbiTest {

  private static final String RECIPIENT =
    "0x1111111111111111111111111111111111111111";

  @Test
  void depositKeyIsDeterministic() {

    String first = WusdAbi.depositKey("DEP-1001");
    String second = WusdAbi.depositKey("DEP-1001");

    assertEquals(first, second);
    assertTrue(first.startsWith("0x"));
    assertEquals(66, first.length());

    assertNotEquals(first, WusdAbi.depositKey("DEP-1002"));
  }

  @Test
  void mintCalldataIncludesDepositRecipientAndAmount() {

    String key = WusdAbi.depositKey("DEP-1001");

    String calldata = WusdAbi.encodeMint(
      key, RECIPIENT,
      BigInteger.valueOf(250_500_000)
    );

    assertTrue(calldata.startsWith("0x"));

    // Function selector: 4 bytes.
    // Three static ABI arguments: 3 * 32 bytes.
    assertEquals(2 + 8 + 3 * 64, calldata.length());

    assertTrue(calldata.toLowerCase().contains(key.substring(2).toLowerCase()));

    assertNotEquals(
      calldata,
      WusdAbi.encodeMint(key, RECIPIENT, BigInteger.valueOf(500_000_000))
    );
  }

  @Test
  void rejectsZeroAmount() {

    assertThrows(
      IllegalArgumentException.class,
      () -> WusdAbi.encodeMint(
        WusdAbi.depositKey("DEP-1001"), RECIPIENT, BigInteger.ZERO)
    );
  }
}

