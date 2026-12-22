# wUSD Stablecoin Bridge — WSL Development Handbook

> Java 25 · Spring Boot 4.1.2 · Gradle · PostgreSQL 17 · Kafka · Foundry · private Hyperledger Besu QBFT.
> This handbook documents the **development** workflow; never use the quickstart signer keys for real funds.

## 1. One-time prerequisites

Install WSL2 Ubuntu, Git, Java 25, Docker Engine + Compose plugin **or** Docker Desktop with WSL2 integration, Node.js/npm, Foundry, curl, and jq for the RPC helper. From the checkout, verify:

```bash
java -version                 # Java 25
./bridge-service/gradlew --version
docker info                   # server reachable; Testcontainers needs Docker API
docker compose version
node --version
forge --version
cast --version
git --version
```

On Docker Desktop, enable WSL integration for this Linux distribution and verify `docker info` from inside WSL. Do not mix a separate Docker Engine with Docker Desktop without deliberately configuring your Docker context.

For best Linux build performance, store the Git clone under `~/projects/mm`, **not** `/mnt/c/`.

## 2. Clone into WSL

```bash
mkdir -p ~/projects/mm && cd ~/projects/mm
git clone https://github.com/mimanshu-maheshwari/wusd-stablecoin-capstone.git
cd wusd-stablecoin-capstone
bash scripts/wsl-setup.sh
```

The setup script restores the ignored Foundry libraries under `contracts/lib/`, runs the Foundry build and tests, and checks the bridge Gradle wrapper version. It requires a running Docker daemon even when invoked without container startup flags. See [bootstrap script and dependency versions](#12-bootstrap-script-and-dependency-versions) for the flags and version overrides.

## 3. Environment configuration

On a fresh checkout, use the tracked [`.env.example`](../.env.example) as the starting point for local Besu and mint settings:

```bash
cp -n .env.example .env.wsl
chmod 600 .env.wsl
# Edit .env.wsl with values for your development deployment.
set -a
source .env.wsl
set +a
```

The template covers the Besu RPC URL, mint chain ID, contract address, and signer address. Set those values after verifying your local chain and deployment. Consult the [bridge configuration](../bridge-service/src/main/resources/application.yml) and the [banking simulator configuration](../core-banking-simulator/src/main/resources/application.yml) for additional settings. Source the file in each shell that needs those variables. Keep `.env.wsl` local and use a Foundry keystore for manual development transactions.

## 4. Everyday Bash commands

From the repository root:

```bash
source scripts/wusd-dev.sh
wusd-help
wusd-infra-up              # start the PostgreSQL and Kafka Compose services
wusd-test                  # ./gradlew test
wusd-forge-test            # forge test -vv
wusd-rpc eth_chainId       # JSON-RPC request
wusd-rpc eth_blockNumber
wusd-rpc web3_clientVersion
wusd-rpc eth_getTransactionCount '["0xADDRESS","pending"]'
wusd-rpc eth_getTransactionReceipt '["0xTX_HASH"]'
wusd-psql 'SELECT version,description,success FROM flyway_schema_history ORDER BY installed_rank;'
```

`wusd-rpc` accepts a method name and optional JSON array of parameters. `txpool_status` requires the TXPOOL RPC namespace. `eth_getTransactionBySenderAndNonce` depends on the running Besu version; use standard transaction-hash lookups when unavailable.

## 5. Start dependencies and run Java

```bash
cd ~/projects/mm/wusd-stablecoin-capstone
docker compose -f infrastructure/docker/compose.yaml up -d
cd bridge-service
./gradlew bootRun
```

`docker exec wusd-postgres psql -U wusd -d wusd -c 'SELECT ...'` uses the local lesson container name and credentials; verify yours with `docker ps`.

## 6. Besu development QBFT network

From the repository root, start the development Besu network:

```bash
bash scripts/wsl-setup.sh --start-besu
source scripts/wusd-dev.sh
wusd-rpc eth_chainId
wusd-rpc eth_blockNumber
```

`--start-besu` generates a QBFT quickstart under `infrastructure/besu/besu-test-network` when the directory is absent. When the directory exists, the script uses its `run.sh`. Check the returned chain ID against your development configuration and confirm the block number advances.

If you regenerate the network or remove its volumes, treat the resulting chain as a fresh deployment. Deploy wUSD again, update the configured contract addresses and signer roles, and use fresh disposable development database state. Preserve the Docker volumes if you need to keep the existing chain. Git transfers source files only.

## 7. Foundry dependencies and deployment

Follow the [wUSD contract README](../contracts/README.md) for Forge commands, constructor arguments, and deployment verification. If you are moving from an older deployment that predates `requestBurn`, deploy the current contract and reconcile any unresolved mint journals before switching the bridge to the new address.

## 8. Transition from PowerShell to Bash

| Old PowerShell | WSL Bash |
|---|---|
| `.\\gradlew.bat test` | `./gradlew test` |
| `$env:NAME = 'value'` | `export NAME='value'` |
| `Remove-Item Env:NAME` | `unset NAME` |
| `Invoke-BesuRpc -Method eth_chainId` | `wusd-rpc eth_chainId` |
| `Invoke-BesuRpc -Method eth_getTransactionReceipt -Params @($hash)` | `wusd-rpc eth_getTransactionReceipt "[\"$hash\"]"` |
| `Invoke-RestMethod` | `curl -fsS` or `wusd-rpc` |
| `C:\\projects\\mm\\...` | `~/projects/mm/...` |
| `Get-ChildItem` | `find`, `ls` |
| `Select-String` | `grep -R`, `rg` |
| PowerShell backtick continuation | Bash backslash continuation |

## 9. Git push from Windows, pull into WSL

Windows PowerShell (original checkout):

```powershell
cd C:\projects\mm\wusd-stablecoin-capstone
git status --short
git remote -v
git diff --check
# Stage explicitly reviewed source, docs, scripts, and sanitized configuration
git add README.md docs scripts bridge-service/src contracts/src contracts/test contracts/foundry.toml
git diff --cached --name-status
git diff --cached --check
git commit -m "chore: document WSL workflow and pin development dependencies"
git push origin main
```

Use your actual branch name if not `main`. Before staging infra, inspect every file for generated keys, JWT secrets and node data.

WSL clone:

```bash
git pull --ff-only
bash scripts/wsl-setup.sh
```

## 10. Troubleshooting

- `docker info` fails: enable Docker Desktop WSL integration or start the chosen Linux Docker Engine; Testcontainers needs access to its socket.
- `forge` missing: run official foundryup installation inside WSL and re-open the shell.
- Gradle permission denied: `chmod +x bridge-service/gradlew`.
- RPC `-32601`: method unsupported or its namespace disabled (`TXPOOL` isn't usually enabled by default).
- RPC `eth_chainId` unexpected: stop before signing, and verify the exact Besu node/container and genesis.
- `NoSuchFileException` in Gradle test binary results: don't run two Gradle test invocations against the same `build/` concurrently; `./gradlew --stop && ./gradlew clean test`.
- Foundry deployment differs after regeneration: this is a different chain state. Deploy anew and use a new development journal.

## 11. Financial safety

Do not enable live mint or payout workers automatically. A successful RPC send is not a receipt, a successful receipt isn't proof of the correct mint, and an unrecognized burn event is not authorization to pay fiat. The banking service must enforce a durable unique payout identity and immutable payload. 

## 12. Bootstrap script and dependency versions

```bash
bash scripts/wsl-setup.sh --help
bash scripts/wsl-setup.sh --start-infra --start-besu
```

`--start-infra` starts the PostgreSQL and Kafka Compose services. `--generate-besu` prepares the Besu directory without starting Besu. `--start-besu` includes generation when needed. Run the script without flags to restore libraries, run the Foundry build and tests, and check the Gradle wrapper version without starting containers.

On a fresh dependency install, the script uses OpenZeppelin `v5.4.0` and the default forge-std branch. Set `WUSD_OZ_REF` to a tested OpenZeppelin tag or branch and `WUSD_FORGE_STD_REF` to a tested forge-std tag or commit to reproduce specific versions. The script prints the installed commits and reuses complete libraries already present in `contracts/lib/`.
