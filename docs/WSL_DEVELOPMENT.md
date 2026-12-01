# wUSD Stablecoin Bridge — WSL Development Handbook

> Java 25 · Spring Boot 4.1.2 · Gradle · PostgreSQL 17 · Kafka · Foundry · private Hyperledger Besu QBFT.
> This handbook documents the **development** workflow; never use the quickstart signer keys for real funds.

## 1. One-time prerequisites

Install WSL2 Ubuntu, Git, Java 25, Docker Engine + Compose plugin **or** Docker Desktop with WSL2 integration, Node.js/npm, and Foundry. Verify:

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
git clone --recurse-submodules <YOUR_GIT_REMOTE_URL> wusd-stablecoin-capstone
cd wusd-stablecoin-capstone
git submodule update --init --recursive
bash scripts/wsl-doctor.sh
```

If `contracts/lib` was installed with `forge install --no-git`, commit dependencies as legitimate submodules or vendor them before pushing from Windows. Never commit a nested Git repository accidentally. Check `git ls-files --stage contracts/lib` and `.gitmodules`.

## 3. Environment configuration

```bash
cp .env.wsl.example .env.wsl
chmod 600 .env.wsl
# Edit only with your own local development values. Do not commit the file.
set -a; source .env.wsl; set +a
```

Never store a private key in README, Git, a committed `.env`, or a public terminal screenshot. Foundry's `--account` keystore support is preferred for manual transactions. Java automated signer integration must use a controlled secret provider and explicit enablement.

## 4. Everyday Bash commands

From the repository root:

```bash
source scripts/wusd-dev.sh
wusd-help
wusd-infra-up              # check actual compose path before running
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
# Adjust to the compose file actually tracked in Git:
docker compose -f infrastructure/docker/compose.yaml up -d
cd bridge-service
./gradlew bootRun
./gradlew clean test
```

`docker exec wusd-postgres psql -U wusd -d wusd -c 'SELECT ...'` uses the local lesson container name and credentials; verify yours with `docker ps`.

## 6. Besu development QBFT network

The official developer quickstart generates a network containing four QBFT validators and an RPC node. If the generated configuration is deliberately excluded because it contains validator keys or local state, recreate a **new development chain**:

```bash
mkdir -p infrastructure/besu
npx @consensys/besu-dev-quickstart --networkType private --outputPath ./infrastructure/besu/besu-test-network --otel false --chainlens false
cd infrastructure/besu/besu-test-network
./run.sh
```

Returning to the root, `wusd-rpc eth_chainId` should give the configured chain ID (often `0x539` / 1337 for the documented quickstart); validate your generated genesis. `wusd-rpc eth_blockNumber` should advance.

**New genesis / regenerated validator setup / deleted volumes = potentially a different chain.** The previously deployed wUSD contract, mint receipts, signer nonce cursor, and block hashes cannot safely be assumed valid there. Rebuild/redeploy development contracts, reconfigure contract addresses and signer roles, and create a **new disposable development database** or explicitly reconcile any prior journals. Never point a production or preexisting financial database at a newly generated chain.

To preserve an existing development chain, **do not regenerate or remove the Docker volumes.** If relocating the same Docker engine's data across a new installation, plan and verify a separate volume backup/restore for *all* Besu nodes and PostgreSQL. Git alone does not transfer volumes.

## 7. Foundry dependencies and deployment

```bash
cd contracts
forge build
forge test -vv
# For already committed submodules:
git submodule update --init --recursive
# Manual deployment — only to the verified development network:
cast wallet address --account wusd-dev-deployer
forge create src/WUSD.sol:WUSD --rpc-url http://localhost:8545 --account wusd-dev-deployer --broadcast --constructor-args "$ADMIN" "$MINTER"
```

`--constructor-args` must be the final option so Forge does not mistake subsequent flags for constructor arguments. Verify deployment via `cast call` before adding it to local config.

**Lesson 14 contract changes require a NEW contract deployment:** the previous non-upgradeable `WUSD` bytecode will not gain `requestBurn` automatically. Do not replace the old contract address and reuse unresolved mint journals without reconciliation.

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
git submodule status
git diff --check
# Stage explicitly reviewed source, docs, scripts, sanitized configuration & submodule pointers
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
git submodule update --init --recursive
```

## 10. Troubleshooting

- `docker info` fails: enable Docker Desktop WSL integration or start the chosen Linux Docker Engine; Testcontainers needs access to its socket.
- `forge` missing: run official foundryup installation inside WSL and re-open the shell.
- `git submodule update` fails: check `.gitmodules` submodule URLs and commit pointers, then retry.
- Gradle permission denied: `chmod +x bridge-service/gradlew`.
- RPC `-32601`: method unsupported or its namespace disabled (`TXPOOL` isn't usually enabled by default).
- RPC `eth_chainId` unexpected: stop before signing, and verify the exact Besu node/container and genesis.
- `NoSuchFileException` in Gradle test binary results: don't run two Gradle test invocations against the same `build/` concurrently; `./gradlew --stop && ./gradlew clean test`.
- Foundry deployment differs after regeneration: this is a different chain state. Deploy anew and use a new development journal.

## 11. Financial safety

Do not enable live mint or payout workers automatically. A successful RPC send is not a receipt, a successful receipt isn't proof of the correct mint, and an unrecognized burn event is not authorization to pay fiat. The banking service must enforce a durable unique payout identity and immutable payload. 

## 12. One-command dev recreation (no volumes committed)

The repository includes `scripts/wsl-setup.sh`. It is safe to rerun: it checks required tools, restores absent Foundry libraries and will **not** overwrite an existing Besu quickstart directory.

```bash
# On WSL in the fresh Git clone:
bash scripts/wsl-setup.sh --help
bash scripts/wsl-setup.sh --generate-besu --start-infra --start-besu
source scripts/wusd-dev.sh
wusd-rpc eth_chainId
```

To recreate just the libraries/build without launching containers, use `bash scripts/wsl-setup.sh`. The script uses OpenZeppelin `v5.4.0` by default. To exactly match your Windows checkout, inspect your existing version before the migration:

```powershell
# Windows PowerShell, before leaving your current checkout:
git -C contracts/lib/openzeppelin-contracts rev-parse HEAD
git -C contracts/lib/forge-std rev-parse HEAD
```

Then use the tested commit in WSL via `WUSD_FORGE_STD_REF=<commit> bash scripts/wsl-setup.sh ...`, and set `WUSD_OZ_REF=<tested-tag>` if different from v5.4.0. For auditability, record your tested commits in a tracked *text* dependency manifest. Pinning is strongly recommended; a fresh clone of an unpinned default branch might change test behavior.

### Safe Windows-to-WSL commit (no Docker volumes)

With the files copied into the Windows repository, use the root `.gitignore` rules in `GITIGNORE-ADDENDUM.txt` (and add `contracts/lib/` if you choose script-managed dependencies rather than Git submodules). Then:

```powershell
git restore --staged -- infrastructure/besu
git add README.md docs/WSL_DEVELOPMENT.md scripts/wsl-setup.sh scripts/wusd-dev.sh scripts/wsl-doctor.sh .gitignore
git diff --cached --name-status
git diff --cached --check
git commit -m "docs: add reproducible WSL Besu and Foundry dev setup"
git push origin main
```

**Never run `git add infrastructure/besu/` or `git add .` without auditing ignore rules and the staged diff.** The fresh quickstart, its validator keys and node files should remain ignored.
