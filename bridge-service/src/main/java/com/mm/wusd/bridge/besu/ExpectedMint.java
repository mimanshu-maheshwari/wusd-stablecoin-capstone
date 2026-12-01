package com.mm.wusd.bridge.besu;

import java.math.BigInteger;

public record ExpectedMint(
  long outboxId,
  long chainId,
  String transactionHash,
  String signer,
  BigInteger nonce,
  String contract,
  String depositKey,
  String recipient,
  BigInteger amountUnits
) {}
