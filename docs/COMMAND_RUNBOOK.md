# wUSD Command Runbook

**Check → Start → Verify → Deploy if needed → Run → Test → Stop**

Run these commands from the repository root in Ubuntu on WSL2 using Bash, unless a step says otherwise. Use the [WSL Development Handbook](WSL_DEVELOPMENT.md) for installation and environment configuration, and the [contract README](../contracts/README.md) for deployment.

## Installation checklist

Complete the local checklist first. Then add the tools and environment for each optional milestone you plan to run.

### Fresh WSL setup and local round trip

- [ ] **Ubuntu on WSL2.** In Windows PowerShell, use `wsl --install -d Ubuntu` on a fresh Windows setup. Confirm Ubuntu reports version 2 with `wsl -l -v`. Install the remaining tools inside Ubuntu and clone under the Linux filesystem, such as `~/projects/mm`. [Microsoft WSL installation](https://learn.microsoft.com/en-us/windows/wsl/install)
- [ ] **Ubuntu command line tools.** In Ubuntu, install Bash, Git, CA certificates, curl, jq, OpenSSL, Python 3, and standard utilities. GNU coreutils supplies `timeout` and `realpath`. `bsdextrautils` supplies `column` for prettier test reports.
- [ ] **Docker with the Compose v2 plugin.** Use Docker Desktop on Windows with WSL integration enabled for Ubuntu, or Docker Engine with the Compose plugin installed inside Ubuntu. Confirm that `docker info` reaches the intended daemon from WSL. [Docker Desktop install](https://docs.docker.com/desktop/setup/install/windows-install/) · [WSL integration](https://docs.docker.com/desktop/features/wsl/) · [Docker Engine on Ubuntu](https://docs.docker.com/engine/install/ubuntu/)
- [ ] **JDK 25.** Install a Linux JDK such as Eclipse Temurin 25. With the Adoptium package repository configured, install `temurin-25-jdk`. Confirm `java` and `javac` both resolve to Java 25 in Ubuntu. The full JDK also provides `keytool`, `jcmd`, and `jfr` for later milestones. [Adoptium installation](https://adoptium.net/installation/)
- [ ] **Node.js with npm and npx.** Install a supported Node.js LTS release inside Ubuntu. The bootstrap script checks all three commands and uses `npx` to generate the Besu quickstart when requested. [Node.js downloads](https://nodejs.org/en/download)
- [ ] **Foundry.** Follow the official Linux installer instructions, reopen the shell if needed so `foundryup` is on `PATH`, then run `foundryup`. Verify both `forge` and `cast`. [Foundry installation](https://www.getfoundry.sh/introduction/installation/)

The Ubuntu packages for the command line tools are:

```bash
sudo apt update
sudo apt install bash git ca-certificates curl jq openssl python3 coreutils bsdextrautils
```

From the repository root, check the environment and let the project bootstrap its dependencies:

```bash
bash scripts/wsl-doctor.sh
java -version
javac -version
npm --version
npx --version
python3 --version
openssl version
timeout --version
bash scripts/wsl-setup.sh
```

The Gradle wrappers download the project’s Gradle distribution and JVM dependencies. Foundry obtains the pinned Solidity compiler from [`foundry.toml`](../contracts/foundry.toml), and the bootstrap script restores OpenZeppelin and forge-std under `contracts/lib/`. Docker pulls PostgreSQL, Kafka, Besu, and any test images when first needed. The first run needs access to the relevant package and image registries. The Gradle wrapper, Foundry, and Docker also provide the Gradle, Solidity, and in-container PostgreSQL/Kafka tools used by the runbook.

Use [Full local round trip](#full-local-round-trip) after the checks pass.

### Optional milestone installations

Tools in this table are in addition to the local checklist. Cluster resources, application images, and local configuration are listed separately so it is clear what still needs to be prepared after a CLI is installed.

| Milestone | Install or make available | Prepare before running |
| --- | --- | --- |
| Infrastructure and banking integration tests | Docker. The core checklist and Gradle wrappers cover the host tools. | Docker must be reachable from WSL and able to pull the Testcontainers images, including Toxiproxy for the infrastructure tests. Build the bank boot JAR before the tagged full-system suite. See [test commands](#6-run-tests-and-find-evidence). |
| Java concurrency and resilience labs | JDK 25. Use its `java`, `javac`, `jcmd`, and `jfr`. | The [structured concurrency lab](../scripts/java25/StructuredConcurrencyLab.java) uses preview features. Run it with `java --enable-preview --source 25 scripts/java25/StructuredConcurrencyLab.java`. Dependency resilience tests use the existing Gradle and Testcontainers setup. |
| [Kubernetes and scaling](#kubernetes-deployment-and-scaling) | [`kubectl` for Linux](https://kubernetes.io/docs/tasks/tools/install-kubectl-linux/) compatible with the cluster. For a local Docker-backed cluster, install [k3d](https://k3d.io/stable/#installation) or use an existing compatible Kubernetes cluster. | A working kubeconfig for the intended context, a storage class for the PVCs, and an existing or installed [Metrics Server](https://github.com/kubernetes-sigs/metrics-server#installation) for the CPU HPA. Build and make available the bridge and bank application images tagged `lesson21`, or adjust the manifests to your image tags. Prepare the PostgreSQL resources, Besu genesis and validator secret, chain and bridge config maps, and the credentials referenced by the manifests. |
| [Reconciliation and independent audit](#reconciliation-and-independent-audit) | Fish for the local rehearsal. The core checklist supplies Cast, Docker, curl, and jq. The scheduled audit also needs the Kubernetes tools above. | For the [Fish audit script](../scripts/audit-e2e.fish), make the local bank, `wusd-postgres`, and audit Besu RPC reachable. Supply `BANK_AUDIT_TOKEN`, `BANK_CHAIN_ID`, `BANK_CONTRACT_ADDRESS`, `WUSD_AUDIT_BESU_RPC_URL`, and `WUSD_AUDIT_DEPLOYMENT_BLOCK` for that deployment. For scheduled audit, prepare the image, chain config, database credentials, and bank auth referenced by the [CronJob](../infrastructure/kubernetes/50-audit.yaml). |
| [Observability](#observability) | Kubernetes tooling, Python 3 for dashboard generation, and a browser for Prometheus and Grafana. Obtain the [OpenTelemetry Java agent JAR](https://github.com/open-telemetry/opentelemetry-java-instrumentation/releases) if building the instrumented application images. | Put the JAR in the [observability Dockerfile](../infrastructure/observability/Dockerfile) build context under the name `opentelemetry-javaagent.jar`. Make the `lesson22` bridge and bank images available to the cluster, and supply the config maps, generated dashboard, and Grafana admin secret referenced by the [stack manifest](../infrastructure/observability/stack.yaml). Prometheus, Grafana, Alertmanager, Tempo, the collector, and Kafka exporter run as cluster workloads. |
| [Performance and load testing](#performance-and-load-testing) | Fish and [Grafana k6](https://grafana.com/docs/k6/latest/set-up/install-k6/). Java Flight Recorder diagnostics use the JDK tools. The Kubernetes observability collector also needs `kubectl`. | Healthy bank and bridge endpoints in a disposable environment, a local bank operation credential, and permission to create simulated deposits. Set the target URLs and `CONFIRM_DISPOSABLE_ENV=yes` when running load. Supply `PROMETHEUS_URL` for observability collection. |
| [Security configuration](#security-configuration-and-disaster-recovery) | Kubernetes tooling, Python 3, OpenSSL, and the JDK's `keytool` for the TLS helper. Install the [Vault CLI](https://developer.hashicorp.com/vault/install) if applying the checked-in Vault policies to a Vault environment. | Make the `lesson23` bridge and bank images available. Prepare the database roles, Kafka TLS material, and auth and monitoring secrets referenced by the security manifests. Applying Vault policies also requires an accessible Vault server and credentials authorized to manage those policies. |
| [Disaster recovery](#security-configuration-and-disaster-recovery) | Kubernetes tooling, Git, OpenSSL, `age` and `age-keygen`, and **Python 3.11 or newer** for the [recovery CLI](../infrastructure/disaster-recovery/dr.py). Ubuntu packages for `age` include both binaries. [age installation](https://github.com/FiloSottile/age#installation) | Prepare the source lab and a distinct restore context named `k3d-wusd-dr`. The target starts without the `wusd` namespace. Prepare an age recipient and identity, an OpenSSL manifest signing key and trusted public key, space for the backup bundle, and the Besu chain identity. The backup and compare commands expect the active lab's Besu RPC at `http://127.0.0.1:18545`. The CLI documents and enforces its workload fencing and storage requirements. |

Install the Ubuntu-packaged optional tools as needed:

```bash
sudo apt install fish age
fish --version
age --version
command -v age-keygen
```

When setting up the corresponding milestones, verify the vendor-installed tools with `kubectl version --client`, `k3d version`, `k6 version`, and `vault version`. For scaling, confirm `kubectl top nodes` returns metrics in the chosen cluster. For recovery, confirm `python3 --version` is at least 3.11 before preparing the backup.

## Everyday WSL flow

### 1. Check the tools

```bash
bash scripts/wsl-doctor.sh
java -version
source scripts/wusd-dev.sh
wusd-help
```

The doctor reports missing tools and Docker connectivity. Confirm Java 25 in the version output.

### 2. Start the dependencies

Choose the row that matches your checkout, then start the bank database.

| Situation | Command | Result |
| --- | --- | --- |
| Fresh clone or missing Foundry libraries | `bash scripts/wsl-setup.sh --start-infra --start-besu` | Restores libraries, starts PostgreSQL, Kafka and Besu, runs Foundry checks, and checks the Gradle wrapper. |
| Existing development environment | `wusd-infra-up` | Starts the bridge PostgreSQL and Kafka Compose services. |
| Existing Besu network is stopped | `(cd infrastructure/besu/besu-test-network && bash ./run.sh)` | Starts the generated network. Skip this if Besu is already running. |

Start the bank database using the same Compose project name each time:

```bash
docker compose -p wusd-bank -f core-banking-simulator/compose.bank.yml up -d bank-postgres
```

If the bank database is already managed by a Compose project with a different name, reuse that project name in the bank commands. Check it with `docker compose ls`.

### 3. Verify readiness

```bash
docker compose -f infrastructure/docker/compose.yaml ps
docker compose -p wusd-bank -f core-banking-simulator/compose.bank.yml ps
docker compose -f infrastructure/besu/besu-test-network/docker-compose.yml ps
docker compose -f infrastructure/docker/compose.yaml exec -T postgres pg_isready -U wusd -d wusd
docker compose -p wusd-bank -f core-banking-simulator/compose.bank.yml exec -T bank-postgres pg_isready -U bank -d bank
wusd-rpc eth_chainId
wusd-rpc eth_blockNumber
```

Check that both databases accept connections, Kafka is running, the Besu chain ID matches your environment, and the block number advances. Set `WUSD_BESU_RPC_URL` before using the RPC helper if the endpoint differs from `http://localhost:8545`.

### 4. Deploy wUSD if needed

Use the [development deployment recipe](../contracts/README.md#deploy-to-development-besu) for a new chain or a changed contract. Record the chain ID, deployed address, deployment block, and signer **address** in your local development notes. Set the applicable mint and burn addresses in the bridge configuration and the matching bank chain and contract settings when exercising the full flow.

When reusing an existing deployment, verify the contract is present at the recorded address before starting workers:

```bash
cast code "$WUSD_ADDRESS" --rpc-url "$RPC_URL"
```

Set `WUSD_ADDRESS` and `RPC_URL` to the local deployment first. The command should return nonempty bytecode.

### 5. Run the services

Open two WSL terminals at the repository root. Export any local settings in the terminal for each service before starting it. The default ports are 8090 for the bank and 8080 for the bridge.

```bash
# Terminal 1
(cd core-banking-simulator && ./gradlew bootRun)
```

```bash
# Terminal 2
(cd bridge-service && ./gradlew bootRun)
```

```bash
# From another terminal
curl -fsS http://localhost:8090/actuator/health
curl -fsS http://localhost:8080/actuator/health
```

Look for `"status":"UP"` on both services. Default startup is suitable for health checks. A deposit-to-payout rehearsal needs a deployed contract, a configured signer, compatible banking endpoints and credentials, and explicit worker settings. Check the [bridge](../bridge-service/src/main/resources/application.yml) and [bank](../core-banking-simulator/src/main/resources/application.yml) configuration before enabling workers.

### 6. Run tests and find evidence

| Goal | Command from the root |
| --- | --- |
| Bridge tests | `(cd bridge-service && ./gradlew test)` |
| Banking tests | `(cd core-banking-simulator && ./gradlew test)` |
| wUSD contract tests | `(cd contracts && forge test --match-path 'test/WUSD*.t.sol' -vv)` |
| Infrastructure tests | `(cd full-system-tests && ./gradlew test)` |
| Full system tests | `(cd core-banking-simulator && ./gradlew bootJar) && (cd full-system-tests && ./gradlew fullSystemTest)` |
| Local regression and environment audit | `bash scripts/test-all.sh` |

Keep Docker available for the Testcontainers suites. The full-system suite starts the packaged banking app and writes its logs under `full-system-tests/build/e2e-logs/`. The local audit script runs bridge and Foundry checks, prints a report directory under `test-reports/audit-*/`, and records passes, failures, and skips in `summary.tsv`. Run the banking and full-system suites separately.

### 7. Stop and keep development state

Stop the two foreground Gradle processes with Ctrl+C, then stop the dependency stacks:

```bash
(cd infrastructure/besu/besu-test-network && bash ./stop.sh)
docker compose -p wusd-bank -f core-banking-simulator/compose.bank.yml stop
docker compose -f infrastructure/docker/compose.yaml stop
```

These commands preserve the containers and their volumes for the next session. The Bash helper `wusd-infra-down` removes the bridge Compose containers and network while preserving named volumes. Use the [handbook's Besu guidance](WSL_DEVELOPMENT.md#6-besu-development-qbft-network) before regenerating a chain or replacing development state.

## Docker and local diagnostics

Run from the repository root. Source `scripts/wusd-dev.sh` if the `wusd-*` helpers are missing.

| I want to… | Command | What to look for |
| --- | --- | --- |
| Find Compose projects | `docker compose ls` | Project names and Compose files. |
| List running and stopped wUSD-related containers | `docker ps -a --filter name=wusd` | Status and port mappings. Use the Besu Compose `ps` command above for its generated names. |
| Follow Kafka logs | `docker compose -f infrastructure/docker/compose.yaml logs --tail 100 -f kafka` | Broker startup and errors. Ctrl+C stops following the logs. |
| Read bank database logs | `docker compose -p wusd-bank -f core-banking-simulator/compose.bank.yml logs --tail 100 bank-postgres` | PostgreSQL startup and connection errors. |
| Restart one local service | `docker compose -f infrastructure/docker/compose.yaml restart kafka` | Kafka restarts. Recheck service readiness afterward. |
| Check bridge migrations | `wusd-psql 'SELECT version, description, success FROM flyway_schema_history ORDER BY installed_rank;'` | Applied migrations after the bridge starts. |
| Inspect a transaction receipt | `wusd-rpc eth_getTransactionReceipt '["0xYOUR_TX_HASH"]'` | Receipt status and logs. A result of `null` means this RPC endpoint has no receipt for the hash. |
| Find the latest local audit report | `ls -td test-reports/audit-*/ \| head -n 1` | Open `summary.tsv` in the printed directory. |

## Full local round trip

Run the [end-to-end rehearsal script](../scripts/run-local-e2e.sh) from the repository root in WSL Bash. It uses Java 25, Docker, Foundry, curl, jq, OpenSSL, Python 3, and the Foundry libraries described in the [WSL handbook](WSL_DEVELOPMENT.md). Docker uses the repository's Besu and Kafka image versions and PostgreSQL 17.

```bash
bash scripts/wsl-doctor.sh
# On a fresh checkout, run bash scripts/wsl-setup.sh to restore Foundry libraries.
bash scripts/run-local-e2e.sh
```

This is the simulated $2.50 deposit, mint, burn, and payout rehearsal. The script starts private PostgreSQL, Kafka, and Besu containers with ports bound to localhost, builds and launches both Spring Boot apps, and uses a new funded account created for the run. It prints its evidence directory under `/tmp/wusd-e2e.*` and removes its app processes, containers, and temporary node key on exit.

### What the rehearsal does

1. Start two PostgreSQL instances, Kafka with separate host and container listeners, and one Besu validator on chain ID `1337`. Confirm blocks advance and create the `fiat.deposited.v1` topic.
2. Deploy `WUSD` using `forge create` with the disposable account as administrator and minter. Record the contract address, deployment transaction, and deployment block.
3. Start the bank with its outbox enabled and the bridge with `WUSD_CLUSTER_WORKERS_ENABLED=true`. Both use the temporary Kafka broker and their own databases. Wait for both health endpoints to return `UP`.
4. Initialize the two bridge cursors after Flyway completes. Use the signer's **pending** nonce and the actual deployment block. The script runs the following against the disposable bridge database. Its lowercase variables come from the verified deployment, so there are no addresses or nonce values to copy from a previous run:

   ```bash
   init_nonce=$(cast nonce "$wallet" --block pending --rpc-url "$rpc")
   docker exec -i "$bridge_db" psql -X -v ON_ERROR_STOP=1 -U wusd -d wusd <<SQL
   INSERT INTO signer_nonce_cursor (chain_id, signer_address, next_nonce)
   VALUES (1337, '$wallet', $init_nonce);
   INSERT INTO burn_scan_cursor (chain_id, contract_address, deployment_block, next_block)
   VALUES (1337, '$contract', $deploy_block, $deploy_block);
   SQL
   ```

5. Post a deposit of USD `2.50` to the bank's `/api/v1/fiat-deposits` endpoint. Wait for the holder's on-chain balance to reach `2500000` base units, one bank mint settlement notice to appear, and the bridge notice status to reach `ACKED`.
6. Generate a burn ID and payout reference, then record matching authorization on **both** sides. The bank uses its authenticated API. The bridge uses a test fixture in its disposable database:

   ```bash
   authorization=$(jq -nc --arg burn "$burn_id" --arg ref "$payout" \
     --arg wallet "$wallet" --argjson amount "$amount" \
     '{burnId:$burn,payoutReference:$ref,wallet:$wallet,amountUnits:$amount}')
   curl -fsS --max-time 10 -H "Authorization: Bearer $token" \
     -H 'Content-Type: application/json' --data "$authorization" \
     "$bank/api/v1/payout-authorizations"

   docker exec -i "$bridge_db" psql -X -v ON_ERROR_STOP=1 -U wusd -d wusd <<SQL
   INSERT INTO redemption_authorization
     (chain_id, contract_address, payout_reference, wallet_address, amount_units, bank_destination_token)
   VALUES (1337, '$contract', '$payout', '$wallet', $amount, 'e2e-destination');
   SQL
   ```

7. Send the burn transaction from the funded holder account:

   ```bash
   cast send "$contract" 'requestBurn(bytes32,bytes32,uint256)' "$burn_id" "$payout" "$amount" \
     --rpc-url "$rpc" --private-key "$key" --legacy --json
   ```

   Check that the burn receipt succeeds, the bridge reports an `ACKED` payout, and the bank records exactly one `BURN_PAYOUT_DEBIT` for the reference and amount. The wallet balance and total supply should both be zero.

A successful run ends with `Full run exit=0`. Open `summary.txt` in the printed directory for ledger counts and transaction IDs, `deposit.json` for the bank receipt, and `burn-receipt.json` for the chain receipt. If a readiness or settlement check times out, inspect `bank.log`, `bridge.log`, and the matching container log there.

## Milestone recipes

### Kubernetes deployment and scaling

Use a prepared capstone cluster and confirm your context before running these commands:

```bash
kubectl config current-context
kubectl -n wusd get pods,svc,pvc,hpa
kubectl -n wusd logs job/bridge-migrate-v13
kubectl -n wusd rollout status deployment/bridge --timeout=120s
kubectl -n wusd rollout status deployment/bank --timeout=120s
```

For a new cluster, use the [Kubernetes manifests](../infrastructure/kubernetes/00-namespace.yaml) in dependency order. Prepare the PostgreSQL services and credentials from the [template](../infrastructure/kubernetes/postgres.template.yaml), load the required images and config maps and secrets, start the [dependencies](../infrastructure/kubernetes/10-dependencies.yaml), and complete the [migration job](../infrastructure/kubernetes/20-migration.yaml) before bringing up the [applications](../infrastructure/kubernetes/30-applications.yaml). Use the [network policies](../infrastructure/kubernetes/40-network-policies.yaml), [audit CronJob](../infrastructure/kubernetes/50-audit.yaml), and [HPA](../infrastructure/kubernetes/60-hpa.yaml) for the corresponding milestones. The HPA needs a working cluster metrics provider. The read-only commands above assume these resources already exist.

### Reconciliation and independent audit

On a configured Kubernetes deployment, inspect the scheduled audit and its completed jobs:

```bash
kubectl -n wusd get cronjob independent-audit
kubectl -n wusd get jobs --sort-by=.metadata.creationTimestamp
kubectl -n wusd logs "job/$AUDIT_JOB"
```

Set `AUDIT_JOB` to the audit job name returned by the listing. Review the audit outcome and the job logs together. The tracked [Fish audit rehearsal](../scripts/audit-e2e.fish) exercises the local bank, Besu, and PostgreSQL against configured values and writes audit evidence. Review its prerequisites before using it on the development environment.

### Observability

The [observability manifests](../infrastructure/observability/stack.yaml) define Prometheus, Grafana, Alertmanager, Tempo, and the OpenTelemetry collector. Once the stack and its required config maps and Grafana secret are ready, open either service from its own terminal:

```bash
kubectl -n wusd port-forward svc/prometheus 9090:9090
```

```bash
kubectl -n wusd port-forward svc/grafana 3000:3000
```

Use Prometheus at `http://localhost:9090/targets` to see scrape status. Open Grafana at `http://localhost:3000` for dashboards. To generate the repository's dashboard JSON locally:

```bash
python3 infrastructure/observability/generate-dashboard.py > /tmp/wusd-dashboard.json
```

### Performance and load testing

Use a disposable environment with healthy bank and bridge services, development credentials, Fish, and k6. The load script creates simulated deposits. Supply the matching local account settings through your environment and start with the `smoke` profile:

```bash
env CONFIRM_DISPOSABLE_ENV=yes BANK_URL=http://localhost:8090 BRIDGE_URL=http://localhost:8080 \
  fish performance/scripts/run-load.fish smoke
```

Read `summary.json` and `k6.log` in the printed `performance/results/<run-id>/` directory. Use the tracked [metrics collector](../performance/scripts/collect-metrics.fish), [observability collector](../performance/scripts/collect-observability.fish), and [report template](../performance/REPORT_TEMPLATE.md) to record the workload and results.

### Security configuration and disaster recovery

For security configuration, start with `kubectl -n wusd get networkpolicy` in the prepared cluster. The repository contains [network policy manifests](../infrastructure/security/management-network.yaml), [Vault policies](../infrastructure/security/vault-bridge-policy.hcl), and an [application patch script](../infrastructure/security/apply-applications.py). Review the required secrets, role setup, and deployment context before applying the security configuration.

For disaster recovery, use the [recovery CLI](../infrastructure/disaster-recovery/dr.py) in its documented order: backup, verify, restore to the separate recovery cluster, then compare the recovered checkpoint before any resumption decision. The CLI enforces workload fencing and checks the restore target. Start by inspecting its arguments or verifying an existing archive with the trusted public key:

```bash
python3 infrastructure/disaster-recovery/dr.py --help
python3 infrastructure/disaster-recovery/dr.py verify \
  --directory "$BACKUP_DIR" --public-key "$BACKUP_PUBLIC_KEY"
```

Set `BACKUP_DIR` to the backup bundle and `BACKUP_PUBLIC_KEY` to the trusted signing public key file. The verification command prints `SIGNATURE AND ARTIFACTS VERIFIED` on success. Use `restore` and `compare` only with the separate recovery context expected by the CLI.

## Record a command while it is fresh

When a new project command works, add an entry to the relevant section with:

- The task, shell, and working directory.
- The exact command with placeholders for credentials and machine-specific values.
- Prerequisites, expected output, and the log or report location.
- Whether it starts services, sends transactions, writes records, or changes persistent state.
- The tracked script, manifest, or commit that defines the command.

The recipes here come from the current checkout. If a command survives only in an earlier project chat, capture it as a candidate and match it to the current files before adding it as a copyable recipe.
