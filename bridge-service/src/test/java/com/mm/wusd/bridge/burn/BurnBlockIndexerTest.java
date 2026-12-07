package com.mm.wusd.bridge.burn;

import com.mm.wusd.bridge.besu.BesuRpcClient;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BurnBlockIndexerTest {

  private final JsonMapper mapper = JsonMapper.builder().build();
  private final BesuRpcClient rpc = mock(BesuRpcClient.class);
  private final BurnRepository repository = mock(BurnRepository.class);
  private final BurnChainVerifier verifier = mock(BurnChainVerifier.class);
  private final BurnBlockIndexer indexer = new BurnBlockIndexer(
    rpc, repository, verifier);

  private static final String CONTRACT =
    "0x2222222222222222222222222222222222222222";

  private static final String BLOCK_HASH = "0x" + "a".repeat(64);
  private static final String PARENT_HASH = "0x" + "b".repeat(64);

  private void stubClaim() {

    when(rpc.chainId()).thenReturn(1337L);
    when(repository.claim(
      eq(1337L), eq(CONTRACT), eq("pod-A"),
      any(Duration.class)
    )).thenReturn(
      new BurnRepository.CursorClaim(1337L, CONTRACT, 25L, "pod-A", 1L));
    when(rpc.call(eq("eth_blockNumber"), eq(List.of()))).thenReturn(
      mapper.readTree("\"0x20\""));
  }

  @Test
  void commitsEmptyBlockWhenCanonical() {

    stubClaim();
    var block = mapper.readTree("""
                                  {
                                    "number": "0x19",
                                    "hash": "%s",
                                    "parentHash": "%s"
                                  }
                                  """.formatted(BLOCK_HASH, PARENT_HASH));

    when(rpc.blockByNumber("0x19")).thenReturn(block);

    when(rpc.call(eq("eth_getLogs"), anyList())).thenReturn(
      mapper.readTree("[]"));

    String result = indexer.scanOne(1337L, CONTRACT, "pod-A", 3);

    assertEquals("BLOCK_COMMITTED", result);

    verify(repository).commitBlock(
      any(BurnRepository.CursorClaim.class),
      any(BurnRepository.ScannedBlock.class),
      eq(List.of())
    );
  }

  @Test
  void changedCanonicalBlockHaltsScanner() {

    stubClaim();

    var firstBlock = mapper.readTree("""
                                       {
                                         "number": "0x19",
                                         "hash": "%s",
                                         "parentHash": "%s"
                                       }
                                       """.formatted(BLOCK_HASH, PARENT_HASH));

    var secondBlock = mapper.readTree("""
                                        {
                                          "number": "0x19",
                                          "hash": "0x%s",
                                          "parentHash": "%s"
                                        }
                                        """.formatted(
      "c".repeat(64),
      PARENT_HASH
    ));

    when(rpc.blockByNumber("0x19")).thenReturn(firstBlock, secondBlock);

    when(rpc.call(eq("eth_getLogs"), anyList())).thenReturn(
      mapper.readTree("[]"));

    String result = indexer.scanOne(1337L, CONTRACT, "pod-A", 3);

    assertEquals("HALTED", result);

    verify(repository).halt(1337L, CONTRACT, "CANONICAL_BLOCK_CHANGED");

    verify(repository, never()).commitBlock(any(), any(), anyList());
  }

  @Test
  void rpcFailureDoesNotAdvanceCursor() {

    stubClaim();

    when(rpc.blockByNumber("0x19")).thenThrow(
      new IllegalStateException("RPC timeout"));

    assertThrows(
      IllegalStateException.class,
      () -> indexer.scanOne(1337L, CONTRACT, "pod-A", 3)
    );

    verify(repository, never()).commitBlock(any(), any(), anyList());
  }
}
