package com.mm.wusd.bridge.reconciliation;

import com.mm.wusd.bridge.besu.BesuRpcClient;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigInteger;

import static com.mm.wusd.bridge.reconciliation.ReconciliationModels.ChainSnapshot;
import static com.mm.wusd.bridge.reconciliation.ReconciliationModels.Scope;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class ChainSupplyReaderTest {

  private final JsonMapper mapper = JsonMapper.builder().build();

  private final BesuRpcClient rpc = mock(BesuRpcClient.class);

  private final ChainSupplyReader reader = new ChainSupplyReader(rpc);

  private static final String HASH = "0x" + "a".repeat(64);

  private static final String OTHER = "0x" + "b".repeat(64);

  private static final Scope SCOPE = new Scope(
    1337L, "0x2222222222222222222222222222222222222222");

  @Test
  void readsSupplyAtExactCheckpoint() {

    when(rpc.chainId()).thenReturn(1337L);

    when(rpc.blockByNumber("0x64")).thenReturn(
      mapper.readTree("{\"hash\":\"" + HASH + "\"}"));

    when(rpc.call(eq("eth_call"), anyList())).thenReturn(
      mapper.readTree("\"0x" + "0".repeat(56) + "2cb41780\""));

    ChainSnapshot result = reader.read(SCOPE, 100L, HASH);

    assertEquals(100L, result.blockNumber());
    assertEquals(HASH, result.blockHash());

    assertEquals(new BigInteger("750000000"), result.totalSupplyUnits());

    verify(rpc, times(2)).blockByNumber("0x64");
  }

  @Test
  void wrongChainIsRejected() {

    when(rpc.chainId()).thenReturn(1L);

    assertThrows(
      IllegalStateException.class,
      () -> reader.read(SCOPE, 100L, HASH)
    );

    verify(rpc, never()).call(anyString(), anyList());
  }

  @Test
  void changedBlockDuringReadIsRejected() {

    when(rpc.chainId()).thenReturn(1337L);

    when(rpc.blockByNumber("0x64")).thenReturn(
      mapper.readTree("{\"hash\":\"" + HASH + "\"}"),
      mapper.readTree("{\"hash\":\"" + OTHER + "\"}")
    );

    when(rpc.call(eq("eth_call"), anyList())).thenReturn(
      mapper.readTree("\"0x" + "0".repeat(56) + "2cb41780\""));

    assertThrows(
      IllegalStateException.class,
      () -> reader.read(SCOPE, 100L, HASH)
    );
  }

  @Test
  void missingHistoricalStateIsRejected() {

    when(rpc.chainId()).thenReturn(1337L);

    when(rpc.blockByNumber("0x64")).thenReturn(
      mapper.readTree("{\"hash\":\"" + HASH + "\"}"));

    when(rpc.call(eq("eth_call"), anyList())).thenThrow(
      new IllegalStateException("Historical state unavailable"));

    assertThrows(
      IllegalStateException.class,
      () -> reader.read(SCOPE, 100L, HASH)
    );
  }
}

