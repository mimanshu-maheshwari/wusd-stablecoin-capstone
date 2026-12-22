package com.mm.wusd.bridge.cluster;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import java.util.Locale;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.web3j.crypto.Hash;
import org.web3j.utils.Numeric;

import com.mm.wusd.bridge.besu.BesuRpcClient;

import tools.jackson.databind.json.JsonMapper;

@Component
@Profile("kubernetes")
public class FinancialDeploymentPreflight implements ApplicationRunner {

  private final Environment environment;
  private final BesuRpcClient rpc;
  private final JsonMapper mapper;
  private final JdbcTemplate jdbc;

  public FinancialDeploymentPreflight(Environment environment, BesuRpcClient rpc, JsonMapper mapper,
      JdbcTemplate jdbc) {

    this.environment = environment;
    this.rpc = rpc;
    this.mapper = mapper;
    this.jdbc = jdbc;
  }

  @Override
  public void run(ApplicationArguments args) {

    boolean workers = environment.getProperty("wusd.cluster-workers.enabled", Boolean.class, false);
    boolean audit = environment.getProperty("wusd.audit.enabled", Boolean.class, false);

    if (!workers && !audit) {
      return;
    }

    String genesis = environment.getProperty("WUSD_EXPECTED_GENESIS_HASH", "");
    String codeHash = environment.getProperty("WUSD_EXPECTED_RUNTIME_CODE_HASH", "");
    String deploymentHash = environment.getProperty("WUSD_EXPECTED_DEPLOYMENT_BLOCK_HASH", "");

    long deploymentBlock = environment.getProperty("WUSD_EXPECTED_DEPLOYMENT_BLOCK", Long.class, -1L);

    if (workers) {

      long chainId = environment.getRequiredProperty("wusd.mint.chain-id", Long.class);

      String contract = environment.getRequiredProperty("wusd.mint.contract-address").toLowerCase(Locale.ROOT);
      String signer = environment.getRequiredProperty("wusd.mint.signer-address").toLowerCase(Locale.ROOT);

      verifyIdentity(rpc, chainId, contract, genesis, deploymentBlock, deploymentHash, codeHash);

      verifyWorkerState(chainId, contract, signer, deploymentBlock);
    }

    if (audit) {

      long chainId = environment.getRequiredProperty("wusd.audit.chain-id", Long.class);

      String contract = environment.getRequiredProperty("wusd.audit.contract").toLowerCase(Locale.ROOT);

      long auditDeploymentBlock = environment.getRequiredProperty("wusd.audit.deployment-block", Long.class);

      require(auditDeploymentBlock == deploymentBlock, "Audit deployment block differs from trusted deployment");

      String auditUrl = environment.getRequiredProperty("wusd.audit.besu-rpc-url");

      BesuRpcClient independentRpc = new BesuRpcClient(auditUrl, mapper);

      verifyIdentity(independentRpc, chainId, contract, genesis, deploymentBlock, deploymentHash, codeHash);
    }
  }

  static void verifyIdentity(BesuRpcClient rpc, long chainId, String contract, String genesis, long deploymentBlock,
      String deploymentHash, String codeHash) {

    require(chainId > 0, "Invalid chain ID");
    requireAddress(contract, "Invalid contract identity");
    requireHash(genesis, "Trusted genesis hash required");
    requireHash(deploymentHash, "Trusted deployment block hash required");
    requireHash(codeHash, "Trusted contract runtime code hash required");
    require(deploymentBlock >= 0, "Trusted deployment block required");

    require(rpc.chainId() == chainId, "Unexpected blockchain chain ID");

    var genesisBlock = rpc.blockByNumber("0x0");

    require(genesisBlock != null && !genesisBlock.isNull(), "Genesis evidence unavailable");

    require(genesis.equalsIgnoreCase(genesisBlock.path("hash").asString()), "Unexpected genesis block");

    String deploymentTag = "0x" + Long.toHexString(deploymentBlock);

    var deployed = rpc.blockByNumber(deploymentTag);

    require(deployed != null && !deployed.isNull(), "Deployment block unavailable");

    require(deploymentHash.equalsIgnoreCase(deployed.path("hash").asString()),
        "Deployment is not on the trusted canonical history");

    var code = rpc.call("eth_getCode", List.of(contract, "latest"));

    require(code != null && !code.isNull(), "Contract code unavailable");

    String runtimeCode = code.asString();

    require(runtimeCode.matches("0x(?:[0-9a-fA-F]{2})+"), "Contract runtime code unavailable or invalid");

    String actualCodeHash = Numeric.toHexString(Hash.sha3(Numeric.hexStringToByteArray(runtimeCode)));

    require(codeHash.equalsIgnoreCase(actualCodeHash), "Contract runtime code hash mismatch");
  }

  private void verifyWorkerState(long chainId, String contract, String signer, long deploymentBlock) {

    requireAddress(signer, "Invalid signer address");

    // External evidence is read before the database queries.
    // This method intentionally does not hold a database transaction.

    BigInteger latest = rpc.transactionCount(signer, "latest");
    BigInteger pending = rpc.transactionCount(signer, "pending");

    require(latest.signum() >= 0 && pending.compareTo(latest) >= 0, "Inconsistent blockchain nonce evidence");

    var cursors = jdbc.query("""
        SELECT next_nonce
        FROM signer_nonce_cursor
        WHERE chain_id = ? AND signer_address = ?
        """, (rs, row) -> rs.getBigDecimal("next_nonce").toBigIntegerExact(), chainId, signer);

    require(cursors.size() == 1, "Authoritative signer cursor has not been initialized");

    BigInteger nextNonce = cursors.getFirst();

    require(nextNonce.compareTo(latest) >= 0, "Database signer cursor is behind canonical blockchain nonce");
    require(nextNonce.compareTo(pending) >= 0, "Database signer cursor is behind pending blockchain nonce");

    Long outstandingReservations = jdbc.queryForObject("""
        SELECT count(*)
        FROM signer_nonce_reservation
        WHERE chain_id = ?
          AND signer_address = ?
          AND account_nonce >= ?
          AND account_nonce < ?
        """, Long.class, chainId, signer, new BigDecimal(latest), new BigDecimal(nextNonce));

    require(outstandingReservations != null, "Nonce reservation evidence unavailable");

    BigInteger expectedReservations = nextNonce.subtract(latest);

    require(expectedReservations.equals(BigInteger.valueOf(outstandingReservations)),
        "Unexplained gap in durable nonce reservations");

    Boolean validBurnCursor = jdbc.queryForObject("""
        SELECT EXISTS (
            SELECT 1
            FROM burn_scan_cursor
            WHERE chain_id = ?
              AND contract_address = ?
              AND deployment_block = ?
              AND next_block >= deployment_block
              AND halted_reason IS NULL
        )
        """, Boolean.class, chainId, contract, deploymentBlock);

    require(Boolean.TRUE.equals(validBurnCursor), "Trusted burn cursor missing, inconsistent, or halted");
  }

  private static void requireAddress(String address, String message) {

    require(address != null && address.matches("0x[0-9a-fA-F]{40}") && !address.equalsIgnoreCase("0x" + "0".repeat(40)),
        message);
  }

  private static void requireHash(String hash, String message) {

    require(hash != null && hash.matches("0x[0-9a-fA-F]{64}"), message);
  }

  private static void require(boolean condition, String message) {

    if (!condition) {
      throw new IllegalStateException(message);
    }
  }
}
