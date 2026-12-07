package com.mm.wusd.bridge.burn;

import java.math.BigInteger;

public record BurnEvent(
  long chainId,
  String contract,
  long blockNumber,
  String blockHash,
  String transactionHash,
  long logIndex,
  String burnId,
  String wallet,
  String payoutReference,
  BigInteger amountUnits
) {}