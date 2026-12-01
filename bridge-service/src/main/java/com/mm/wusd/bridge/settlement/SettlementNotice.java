package com.mm.wusd.bridge.settlement;

import java.math.BigInteger;

public record SettlementNotice(
  long id,
  String depositId,
  String idempotencyKey,
  String transactionHash,
  long chainId,
  String contractAddress,
  String depositKey,
  String recipient,
  BigInteger amountUnits,
  String claimedBy,
  long leaseToken
) {}

