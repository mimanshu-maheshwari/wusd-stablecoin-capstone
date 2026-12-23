# wUSD Stablecoin Bridge

[![Tutorial website status][tutorial-status]][tutorial-site]
![Java 25](https://img.shields.io/badge/Java-25-informational)
![Bash labs](https://img.shields.io/badge/Labs-Bash-366837)
![Hyperledger Besu](https://img.shields.io/badge/Network-Hyperledger%20Besu-4C4BD7)
![Kubernetes](https://img.shields.io/badge/Deployment-Kubernetes-326CE5)

**[Open the interactive wUSD tutorial][tutorial-site]**

[tutorial-site]: https://mimanshu-maheshwari.github.io/wusd-blockchain-tutorial/
[tutorial-status]: https://img.shields.io/website?url=https%3A%2F%2Fmimanshu-maheshwari.github.io%2Fwusd-blockchain-tutorial%2F&label=Tutorial&up_message=up&down_message=down

A Java, Spring Boot, and Hyperledger Besu capstone that models how bank deposits become wUSD and how wUSD burns become bank payouts. The banking ledger and fiat movements are simulated. The wUSD contract executes on a private Besu development network.

## How the bridge works

1. **Deposit and mint.** The banking simulator records a deposit and publishes a Kafka event. The bridge records the event in PostgreSQL and queues mint work. The wUSD contract accepts one mint per deposit key. The bridge verifies the on-chain result before recording settlement and notifying the banking simulator.
2. **Burn and payout.** A holder calls the wUSD contract to burn tokens and provide a payout reference. The bridge indexes and verifies the burn on Besu, then sends a payout request to the banking simulator. The simulator records the payout in its ledger.
3. **Reconciliation and audit.** The bridge compares banking, bridge, and on-chain records to report discrepancies.

## Components

| Directory | Responsibility |
| --- | --- |
| `core-banking-simulator/` | Spring Boot banking simulator with its own ledger and Kafka publishing |
| `bridge-service/` | Spring Boot service for deposit intake, minting, burns, payouts, reconciliation, and audit |
| [`contracts/`](contracts/README.md) | Solidity wUSD ERC-20 contract and Foundry tests |
| `infrastructure/` | Local PostgreSQL and Kafka Compose services, plus Kubernetes, observability, and disaster recovery configuration |
| `full-system-tests/` | Integration tests for the services and their dependencies |

## Local development on WSL2

Follow the [wUSD Command Runbook](docs/COMMAND_RUNBOOK.md) for the everyday WSL and Docker flow, troubleshooting commands, and milestone recipes.

Use Ubuntu on WSL2 and keep the checkout on the Linux filesystem, for example under `~/projects/mm`. You'll need Java 25, Git, Docker with Compose v2, Node.js/npm, Foundry, curl, and jq for the RPC helper. See the [WSL Development Handbook](docs/WSL_DEVELOPMENT.md) for environment configuration, service startup, and recovery guidance.

From the repository root, prepare the Foundry dependencies and start PostgreSQL, Kafka, and the Besu development network:

```bash
bash scripts/wsl-setup.sh --start-infra --start-besu
source scripts/wusd-dev.sh
wusd-rpc eth_chainId
wusd-rpc eth_blockNumber
```

`--start-besu` generates a network if one is missing. Running the setup script without flags prepares the Solidity dependencies, runs the Foundry build and tests, and checks the Gradle wrapper. Docker must be available in either case.

The bootstrap starts the dependencies. Follow the [contract deployment instructions](contracts/README.md#deploy-to-development-besu) and the [WSL handbook](docs/WSL_DEVELOPMENT.md) to deploy wUSD and configure the Java services. The default development configuration leaves the mint outbox worker, burn indexer, and payout worker disabled until explicitly enabled.

The checkout excludes local PostgreSQL volumes, Besu chain data, validator keys, and Foundry keystores. If you generate a new chain, deploy wUSD again and use fresh disposable development journal and nonce state.

## Run the component tests

From the repository root, after preparing dependencies:

```bash
(cd bridge-service && ./gradlew test)
(cd core-banking-simulator && ./gradlew test)
(cd contracts && forge test)
```

The integration tests that use Testcontainers require Docker. The `full-system-tests` module defines a separate `fullSystemTest` Gradle task for tests tagged `full-system`.
