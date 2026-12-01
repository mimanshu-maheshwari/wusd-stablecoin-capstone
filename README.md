# wUSD Stablecoin Bridge

A hands-on Java, Spring Boot and Hyperledger Besu capstone project.

## Current milestone

Stage 1, Lesson 1: Java project setup and Gradle.

## Components

- bridge-service: Main Spring Boot application
- mock-core-banking: Simulated banking ledger (planned)
- smart-contracts: wUSD ERC-20 contract (planned)
- infrastructure: Docker, Besu and Kubernetes (planned)

## Requirements

- JDK 25
- Git
- Gradle wrapper included in bridge-service

## Build and test

```bash
cd bridge-service
./gradlew clean build
```

## Run

```bash
./gradlew bootRun
```

## Verify

```bash
curl http://localhost:8080/api/v1/hello
curl http://localhost:8080/actuator/health
```

## Status

The application provides HTTP and health endpoints. It does not yet handle real fiat deposits or block-chain transactions.

## WSL2 / Ubuntu development (reproducible setup)

This project is developed in Ubuntu on WSL2. Keep the checkout on the Linux filesystem (`~/projects/mm`), not under `/mnt/c`, for faster Gradle/Foundry builds. Docker Desktop WSL integration (or one intentional Linux Docker Engine), Java 25, Node.js/npm, Foundry, Git and Docker Compose v2 are prerequisites.

The source repository stores **no PostgreSQL Docker volumes, Besu blockchain data, validator private keys, or local Foundry keystores**. `contracts/lib/` can be recreated from public dependencies. Regenerating the Besu quickstart creates a **new development chain**: redeploy wUSD and create new *disposable development* journal/nonce state; never point old financial records at the new chain.

### Bootstrap on a fresh WSL clone

```bash
mkdir -p ~/projects/mm && cd ~/projects/mm
git clone https://github.com/mimanshu-maheshwari/wusd-stablecoin-capstone.git
cd wusd-stablecoin-capstone
# Optional: set tested forge-std commit, see docs/WSL_DEVELOPMENT.md
bash scripts/wsl-setup.sh --generate-besu --start-infra --start-besu
source scripts/wusd-dev.sh
wusd-rpc eth_chainId
wusd-rpc eth_blockNumber
cd bridge-service && ./gradlew clean test
```

Without starting containers, run `bash scripts/wsl-setup.sh` to restore Foundry dependencies and validate local builds. The script refuses to overwrite an existing Besu network. To inspect commands before running, use `bash scripts/wsl-setup.sh --help`.

### Reuse old PowerShell commands as Bash helpers

```bash
source scripts/wusd-dev.sh
wusd-help
wusd-rpc eth_getTransactionCount '["0xYOUR_SIGNER","pending"]'
wusd-rpc eth_getTransactionReceipt '["0xYOUR_TX_HASH"]'
wusd-psql 'SELECT version,description,success FROM flyway_schema_history ORDER BY installed_rank;'
```

Full setup, secure Git workflow, RPC namespace notes and environment migration: **[WSL Development Handbook](docs/WSL_DEVELOPMENT.md)**.
