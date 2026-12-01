package com.mm.wusd.bridge.besu;

import java.math.BigInteger;

public record VerifiedMint(
  long outboxId,
  long chainId,
  String transactionHash,
  String blockHash,
  long blockNumber,
  long logIndex,
  String contract,
  String depositKey,
  String recipient,
  BigInteger amountUnits
) {}

