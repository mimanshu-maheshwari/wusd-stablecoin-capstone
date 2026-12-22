package com.mm.wusd.bridge.cluster;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.web3j.crypto.Hash;
import org.web3j.utils.Numeric;

import com.mm.wusd.bridge.besu.BesuRpcClient;

import tools.jackson.databind.json.JsonMapper;

class FinancialDeploymentPreflightTest {

  private static final long CHAIN_ID = 1337L;
  private static final long DEPLOYMENT_BLOCK = 20L;

  private static final String CONTRACT = "0x" + "11".repeat(20);
  private static final String GENESIS = "0x" + "22".repeat(32);
  private static final String DEPLOYMENT_HASH = "0x" + "33".repeat(32);

  private static final String CODE = "0x6001600055";

  private static final String CODE_HASH = Numeric.toHexString(Hash.sha3(Numeric.hexStringToByteArray(CODE)));

  private final JsonMapper mapper = JsonMapper.builder().build();

  private BesuRpcClient configuredRpc() {

    BesuRpcClient rpc = mock(BesuRpcClient.class);

    when(rpc.chainId()).thenReturn(CHAIN_ID);

    when(rpc.blockByNumber("0x0")).thenReturn(mapper.readTree("""
        {"hash":"%s"}
        """.formatted(GENESIS)));

    when(rpc.blockByNumber("0x14")).thenReturn(mapper.readTree("""
        {"hash":"%s"}
        """.formatted(DEPLOYMENT_HASH)));

    when(rpc.call("eth_getCode", List.of(CONTRACT, "latest"))).thenReturn(mapper.readTree("\"" + CODE + "\""));

    return rpc;
  }

  @Test
  void acceptsMatchingTrustedDeployment() {

    BesuRpcClient rpc = configuredRpc();

    assertDoesNotThrow(() -> FinancialDeploymentPreflight.verifyIdentity(
        rpc, CHAIN_ID, CONTRACT, GENESIS, DEPLOYMENT_BLOCK, DEPLOYMENT_HASH, CODE_HASH));
  }

  @Test
  void rejectsSameChainIdWithDifferentGenesis() {

    BesuRpcClient rpc = configuredRpc();

    when(rpc.blockByNumber("0x0")).thenReturn(mapper.readTree("""
        {"hash":"%s"}
        """.formatted("0x" + "44".repeat(32))));

    assertThrows(IllegalStateException.class, () -> FinancialDeploymentPreflight.verifyIdentity(
        rpc, CHAIN_ID, CONTRACT, GENESIS, DEPLOYMENT_BLOCK, DEPLOYMENT_HASH, CODE_HASH));
  }

  @Test
  void rejectsDifferentCanonicalDeploymentBlock() {

    BesuRpcClient rpc = configuredRpc();

    when(rpc.blockByNumber("0x14")).thenReturn(mapper.readTree("""
        {"hash":"%s"}
        """.formatted("0x" + "55".repeat(32))));

    assertThrows(IllegalStateException.class, () -> FinancialDeploymentPreflight.verifyIdentity(
        rpc, CHAIN_ID, CONTRACT, GENESIS, DEPLOYMENT_BLOCK, DEPLOYMENT_HASH, CODE_HASH));
  }

  @Test
  void rejectsDifferentRuntimeCode() {

    BesuRpcClient rpc = configuredRpc();

    when(rpc.call("eth_getCode", List.of(CONTRACT, "latest"))).thenReturn(mapper.readTree("\"0x6002600055\""));

    assertThrows(IllegalStateException.class, () -> FinancialDeploymentPreflight.verifyIdentity(
        rpc, CHAIN_ID, CONTRACT, GENESIS, DEPLOYMENT_BLOCK, DEPLOYMENT_HASH, CODE_HASH));
  }

  @Test
  void rejectsMissingTrustedHashesWithoutCallingBesu() {

    BesuRpcClient rpc = mock(BesuRpcClient.class);

    assertThrows(IllegalStateException.class, () -> FinancialDeploymentPreflight.verifyIdentity(
        rpc, CHAIN_ID, CONTRACT, "", DEPLOYMENT_BLOCK, DEPLOYMENT_HASH, CODE_HASH));

    verifyNoInteractions(rpc);
  }
}
