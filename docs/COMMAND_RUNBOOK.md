# wUSD Command Runbook

**Check → Start → Verify → Deploy if needed → Run → Test → Stop**

Run these commands from the repository root in Ubuntu on WSL2 using Bash, unless a step says otherwise. Use the [WSL Development Handbook](WSL_DEVELOPMENT.md) for installation and environment configuration, and the [contract README](../contracts/README.md) for deployment.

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
