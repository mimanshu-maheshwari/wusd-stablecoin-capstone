package com.mm.wusd.bridge.audit;

import java.time.Instant;

import com.mm.wusd.bridge.audit.AuditModel.ChainSnapshot;

@FunctionalInterface
public interface CanonicalChainEvidence {

  ChainSnapshot fetchSnapshot(Instant cutoff);
}
