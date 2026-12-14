package com.mm.wusd.bank;

import static com.mm.wusd.bank.BankModel.*;

import java.time.Instant;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class BankController {

  private final BankAuthentication authentication;

  private final BankLedgerService ledger;

  private final BankSnapshotService snapshots;

  public BankController(
      BankAuthentication authentication,
      BankLedgerService ledger,
      BankSnapshotService snapshots) {
    this.authentication = authentication;
    this.ledger = ledger;
    this.snapshots = snapshots;
  }

  @PostMapping("/api/v1/fiat-deposits")
  public DepositResponse deposit(
      @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,

      @RequestBody DepositRequest request) {

    authentication.requireOperation(
        authorization);

    return ledger.deposit(request);
  }

  @PostMapping("/api/v1/payout-authorizations")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void authorize(
      @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,

      @RequestBody PayoutAuthorizationRequest request) {

    authentication.requireOperation(
        authorization);

    ledger.authorizePayout(request);
  }

  @PutMapping("/api/v1/fiat-payouts/{payoutId}")
  public PayoutResponse payout(
      @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,

      @RequestHeader("Idempotency-Key") String idempotencyKey,

      @PathVariable String payoutId,

      @RequestBody PayoutRequest request) {

    authentication.requireOperation(
        authorization);

    return ledger.payout(
        payoutId,
        idempotencyKey,
        request);
  }

  @GetMapping("/internal/v1/audit/ledger-snapshot")
  public SnapshotPage snapshot(
      @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,

      @RequestParam("asOf") Instant asOf,

      @RequestParam(value = "cursor", required = false) String cursor) {

    authentication.requireAudit(
        authorization);

    return snapshots.snapshot(
        asOf,
        cursor);
  }
}
