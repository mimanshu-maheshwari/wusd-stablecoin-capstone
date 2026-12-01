package com.mm.wusd.bridge.besu;

import org.web3j.abi.Utils;
import org.web3j.abi.FunctionEncoder;
import org.web3j.abi.FunctionReturnDecoder;
import org.web3j.abi.TypeReference;
import org.web3j.abi.datatypes.Address;
import org.web3j.abi.datatypes.Bool;
import org.web3j.abi.datatypes.Function;
import org.web3j.abi.datatypes.Type;
import org.web3j.abi.datatypes.generated.Bytes32;
import org.web3j.abi.datatypes.generated.Uint256;
import org.web3j.crypto.Hash;
import org.web3j.utils.Numeric;

import java.math.BigInteger;
import java.util.List;

public final class WusdAbi {

  private WusdAbi() {}

  public static String depositKey(String depositId) {

    if (depositId == null || depositId.isBlank()) {
      throw new IllegalArgumentException("Deposit ID cannot be empty");
    }

    return Hash.sha3String(depositId);
  }

  public static String encodeMint(
    String depositKey, String recipient,
    BigInteger amountUnits
  ) {

    if (amountUnits == null || amountUnits.signum() <= 0) {
      throw new IllegalArgumentException("Mint amount must be positive");
    }

    byte[] keyBytes = Numeric.hexStringToByteArray(depositKey);

    if (keyBytes.length != 32) {
      throw new IllegalArgumentException("Deposit key must be 32 bytes");
    }

    Function function = new Function(
      "mintOnce", List.of(
      new Bytes32(keyBytes), new Address(recipient),
      new Uint256(amountUnits)
    ), List.of()
    );

    return FunctionEncoder.encode(function);
  }

  public static String encodeMintRecord(
    String depositKey
  ) {

    Function function = new Function(
      "mintRecord",
      List.of(new Bytes32(Numeric.hexStringToByteArray(depositKey))), List.of(
      new TypeReference<Address>() {}, new TypeReference<Uint256>() {},
      new TypeReference<Bool>() {}
    )
    );

    return FunctionEncoder.encode(function);
  }

  public static MintRecord decodeMintRecord(
    String encoded
  ) {
    List<Type> values = FunctionReturnDecoder.decode(
      encoded, List.of(
        new TypeReference<Type>() {
          @Override
          public java.lang.reflect.Type getType() {
            return Address.class;
          }
        }, new TypeReference<Type>() {
          @Override
          public java.lang.reflect.Type getType() {
            return Uint256.class;
          }
        }, new TypeReference<Type>() {
          @Override
          public java.lang.reflect.Type getType() {
            return Bool.class;
          }
        }
      )
    );

    if (values.size() != 3) {
      throw new IllegalStateException("Invalid mintRecord response");
    }

    return new MintRecord(
      (String) values.get(0).getValue(), (BigInteger) values.get(1).getValue(),
      (Boolean) values.get(2).getValue()
    );
  }

  public record MintRecord(
    String recipient, BigInteger amount, boolean processed
  ) {}
}
