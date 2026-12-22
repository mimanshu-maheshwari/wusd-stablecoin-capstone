package com.mm.wusd.bank;

import static com.mm.wusd.bank.BankModel.*;

import java.math.BigDecimal;
import java.time.Instant;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
public class BankController {

  private final BankAuthentication authentication;
  private final BankLedgerService ledger;
  private final BankSnapshotService snapshots;

  public BankController(BankAuthentication authentication, BankLedgerService ledger, BankSnapshotService snapshots) {
    this.authentication = authentication;
    this.ledger = ledger;
    this.snapshots = snapshots;
  }

  @PostMapping("/api/v1/fiat-deposits")
  public DepositResponse deposit(
      @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
      @RequestBody DepositRequest request) {

    authentication.requireDeposit(authorization);
    validateDepositBoundary(request);

    return ledger.deposit(request);
  }

  @PostMapping("/api/v1/payout-authorizations")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void authorize(
      @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
      @RequestBody PayoutAuthorizationRequest request) {

    authentication.requirePayoutAuthorization(authorization);
    ledger.authorizePayout(request);
  }

  @PutMapping("/api/v1/fiat-payouts/{payoutId}")
  public PayoutResponse payout(
      @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
      @RequestHeader("Idempotency-Key") String idempotencyKey,
      @PathVariable String payoutId,
      @RequestBody PayoutRequest request) {

    authentication.requireOperation(authorization);

    return ledger.payout(payoutId, idempotencyKey, request);
  }

  @GetMapping("/internal/v1/audit/ledger-snapshot")
  public SnapshotPage snapshot(
      @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
      @RequestParam("asOf") Instant asOf,
      @RequestParam(value = "cursor", required = false) String cursor) {

    authentication.requireAudit(authorization);

    return snapshots.snapshot(asOf, cursor);
  }

  private static void validateDepositBoundary(DepositRequest request) {

    if (request.depositId() == null || !request.depositId().matches("[A-Za-z0-9._:-]{1,128}")
        || request.userId() == null || !request.userId().matches("[A-Za-z0-9._:-]{1,128}")) {
      throw BankErrors.badRequest("Invalid deposit identity");
    }

    BigDecimal amount = request.amount();

    if (amount == null || amount.signum() <= 0 || amount.scale() > 6
        || (long) amount.precision() - amount.scale() > 12) {
      throw BankErrors.badRequest("Invalid deposit amount");
    }

    String wallet = BankEventKeys.wallet(request.walletAddress());

    if (wallet.equals("0x" + "0".repeat(40))) {
      throw BankErrors.badRequest("Zero recipient is not permitted");
    }

    if (!"USD".equals(request.currency())) {
      throw BankErrors.badRequest("Unsupported currency");
    }
  }
}
