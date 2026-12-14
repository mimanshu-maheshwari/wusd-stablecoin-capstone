package com.mm.wusd.bank;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Locale;

import org.bouncycastle.jcajce.provider.digest.Keccak;

public final class BankEventKeys {

  private static final BigInteger MAX_UINT256 = BigInteger.ONE.shiftLeft(256)
      .subtract(BigInteger.ONE);

  private BankEventKeys() {
  }

  public static String depositKey(String depositId) {

    String id = identifier(depositId);

    var keccak = new Keccak.Digest256();

    byte[] hash = keccak.digest(
        id.getBytes(StandardCharsets.UTF_8));

    return "0x" + HexFormat.of().formatHex(hash);
  }

  public static String identifier(String value) {

    if (value == null
        || !value.matches(
            "[A-Za-z0-9._:-]{1,160}")) {

      throw BankErrors.badRequest(
          "Invalid business identifier");
    }

    return value;
  }

  public static String wallet(String value) {

    if (value == null
        || !value.matches(
            "0x[0-9a-fA-F]{40}")) {

      throw BankErrors.badRequest(
          "Invalid Ethereum address");
    }

    return value.toLowerCase(Locale.ROOT);
  }

  public static String bytes32(String value) {

    if (value == null
        || !value.matches(
            "0x[0-9a-fA-F]{64}")) {

      throw BankErrors.badRequest(
          "Invalid bytes32 value");
    }

    return value.toLowerCase(Locale.ROOT);
  }

  public static BigInteger units(BigDecimal amount) {

    if (amount == null) {
      throw BankErrors.badRequest(
          "Amount is required");
    }

    try {
      return positive(
          amount.movePointRight(6)
              .toBigIntegerExact());
    } catch (ArithmeticException exception) {

      throw BankErrors.badRequest(
          "Amount exceeds six decimal places");
    }
  }

  public static BigInteger positive(BigInteger value) {

    if (value == null
        || value.signum() <= 0
        || value.compareTo(MAX_UINT256) > 0) {

      throw BankErrors.badRequest(
          "Amount must be a positive uint256");
    }

    return value;
  }
}
