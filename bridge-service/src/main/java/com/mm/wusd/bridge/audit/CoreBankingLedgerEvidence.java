package com.mm.wusd.bridge.audit;

import java.time.Instant;

import com.mm.wusd.bridge.audit.AuditModel.BankSnapshot;

@FunctionalInterface
public interface CoreBankingLedgerEvidence {

  BankSnapshot fetchSnapshot(Instant cutoff);
}
