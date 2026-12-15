package com.mm.wusd.e2e;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.testcontainers.containers.output.Slf4jLogConsumer;
import java.time.Duration;
import java.util.List;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.utility.MountableFile;
import org.testcontainers.containers.wait.strategy.Wait;

import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

public class InfrastructureEnvironment implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(InfrastructureEnvironment.class);

  private static final String PREFIX = "test-environment.";
  private final TestSettings settings = new TestSettings();
  private final Network network = Network.newNetwork();
  private final PostgreSQLContainer bridgeDatabase;
  private final PostgreSQLContainer bankDatabase;
  private final KafkaContainer kafka;
  private final GenericContainer<?> besu;
  private final GenericContainer<?> toxiproxy;

  public InfrastructureEnvironment() {

    DockerImageName postgresImage = DockerImageName.parse(
        property("images.postgres"));

    bridgeDatabase = new PostgreSQLContainer(postgresImage)
        .withDatabaseName(property("postgres.database"))
        .withUsername(property("postgres.username"))
        .withPassword(property("postgres.password"))
        .withNetwork(network)
        .withNetworkAliases("bridge-postgres");

    bankDatabase = new PostgreSQLContainer(
        postgresImage).withDatabaseName(property("bank.database"))
        .withUsername(property("bank.username"))
        .withPassword(property("bank.password"))
        .withNetwork(network)
        .withNetworkAliases("bank-postgres");

    kafka = new KafkaContainer(
        DockerImageName.parse(property("images.kafka")))
        .withNetwork(network)
        .withNetworkAliases("kafka");

    besu = new GenericContainer<>(DockerImageName.parse(property("images.besu")))
        .withNetwork(network)
        .withLogConsumer(new Slf4jLogConsumer(LOG).withPrefix("BESU"))
        .withNetworkAliases("besu")
        .withExposedPorts(8545)
        .withCopyToContainer(
            MountableFile.forClasspathResource("besu-genesis.json"),
            "/besu-genesis.json")
        .withCommand(
            "--genesis-file=/besu-genesis.json",
            "--rpc-http-enabled=true",
            "--rpc-http-host=0.0.0.0",
            "--rpc-http-port=8545",
            "--rpc-http-api=ETH,NET,WEB3",
            "--host-allowlist=*",
            "--min-gas-price=0")
        .waitingFor(Wait.forListeningPort())
        .withStartupTimeout(Duration.ofSeconds(120));

    toxiproxy = new GenericContainer<>(DockerImageName.parse(property("images.toxiproxy")))
        .withNetwork(network)
        .withNetworkAliases("toxiproxy")
        .withExposedPorts(8474, 8666)
        .waitingFor(
            Wait.forHttp("/version")
                .forPort(8474)
                .forStatusCode(200));
  }

  public void start() {

    try {

      bridgeDatabase.start();
      bankDatabase.start();
      kafka.start();
      besu.start();

      LOG.info("Besu RPC endpoint: {}", besuRpcUrl());

      LOG.info("Besu container running: {}", besu.isRunning());

      RpcClient rpc = new RpcClient(besuRpcUrl());

      Eventually.await(
          "Besu RPC readiness",
          Duration.ofSeconds(60),
          () -> rpc.chainId() > 0);

      LOG.info("Besu chain ID: {}", rpc.chainId());
      toxiproxy.start();

    } catch (RuntimeException | AssertionError exception) {

      try {
        LOG.error("Besu container logs:\n{}", besu.getLogs());
      } catch (Exception logException) {
        LOG.warn("Could not retrieve Besu logs", logException);
      }
      close();
      throw exception;
    }
  }

  public String bridgeJdbcUrl() {

    return bridgeDatabase.getJdbcUrl();
  }

  public String bankJdbcUrl() {

    return bankDatabase.getJdbcUrl();
  }

  public String bridgeUsername() {

    return bridgeDatabase.getUsername();
  }

  public String bridgePassword() {

    return bridgeDatabase.getPassword();
  }

  public String bankUsername() {

    return bankDatabase.getUsername();
  }

  public String bankPassword() {

    return bankDatabase.getPassword();
  }

  public String kafkaBootstrapServers() {

    return kafka.getBootstrapServers();
  }

  public String besuRpcUrl() {

    return "http://"
        + besu.getHost()
        + ":"
        + besu.getMappedPort(8545);
  }

  public String toxiproxyApiUrl() {

    return "http://"
        + toxiproxy.getHost()
        + ":"
        + toxiproxy.getMappedPort(8474);
  }

  public String proxiedBesuRpcUrl() {

    return "http://"
        + toxiproxy.getHost()
        + ":"
        + toxiproxy.getMappedPort(8666);
  }

  public String bankAuditToken() {

    return property(
        "bank.audit-token");
  }

  public String bankOperationToken() {

    return property(
        "bank.operation-token");
  }

  public void stopKafka() {

    kafka.getDockerClient()
        .pauseContainerCmd(
            kafka.getContainerId())
        .exec();
  }

  public void resumeKafka() {

    kafka.getDockerClient()
        .unpauseContainerCmd(
            kafka.getContainerId())
        .exec();
  }

  public String besuLogs() {

    return besu.getLogs();
  }

  private String property(String name) {

    return settings.string(
        PREFIX + name);
  }

  @Override
  public void close() {

    List<AutoCloseable> resources = List.of(
        toxiproxy,
        besu,
        kafka,
        bankDatabase,
        bridgeDatabase,
        network);

    for (AutoCloseable resource : resources) {

      try {

        resource.close();

      } catch (Exception exception) {

        System.err.println(
            "Infrastructure cleanup failed: "
                + exception.getMessage());
      }
    }
  }
}
