#!/usr/bin/env bash
# Run the deposit, mint, burn and payout flow against disposable local services.
set -Eeuo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$repo_root"

for tool in docker java forge cast curl jq openssl python3 timeout; do
  command -v "$tool" >/dev/null || { printf 'Missing prerequisite: %s\n' "$tool" >&2; exit 1; }
done
docker info >/dev/null
if [[ ! -f contracts/lib/openzeppelin-contracts/contracts/token/ERC20/ERC20.sol ||
      ! -f contracts/lib/forge-std/src/Test.sol ]]; then
  echo 'Foundry dependencies are missing. Run bash scripts/wsl-setup.sh first.' >&2
  exit 1
fi

umask 077
work=$(mktemp -d -t wusd-e2e.XXXXXXXX)
echo "Run evidence: $work"; echo "$" >"$work/run.pid"
id="wusd-e2e-$(basename "$work" | cut -d. -f2 | tr '[:upper:]' '[:lower:]')"
containers=()
pids=()
cleanup() {
  result=$?
  trap - EXIT
  for pid in "${pids[@]}"; do kill "$pid" 2>/dev/null || true; done
  for name in "${containers[@]}"; do docker logs "$name" >"$work/$name.log" 2>&1 || true; docker rm -fv "$name" >>"$work/cleanup.log" 2>&1 || true; done
  for pid in "${pids[@]}"; do wait "$pid" 2>/dev/null || true; done
  rm -f -- "$work/node.key"
  echo "Full run exit=$result; logs: $work"
  exit "$result"
}
trap cleanup EXIT
trap 'exit 130' INT TERM
port() { python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1])'; }
wait_for() {
  local label=$1 i
  shift
  for ((i=0;i<80;i++)); do if "$@" >/dev/null 2>&1; then echo "Ready: $label"; return 0; fi; sleep 2; done
  echo "Timed out: $label" >&2; return 1
}
dbp=$(port); bankp=$(port); kp=$(port); rp=$(port); bp=$(port); ap=$(port)
rpc="http://127.0.0.1:$rp"; bank="http://127.0.0.1:$bp"; bridge="http://127.0.0.1:$ap"
bridge_db="$id-db"; bank_db="$id-bankdb"; kafka="$id-kafka"; besu="$id-besu"
key=$(openssl rand -hex 32)
wallet=$(cast wallet address --private-key "$key")
wallet=${wallet,,}
printf '%s\n' "$key" >"$work/node.key"
chmod 644 "$work/node.key"
sed "s/9811ebc35d7b06b3fa8dc5809a1f9c52751e1deb/${wallet#0x}/g" full-system-tests/src/test/resources/besu-genesis.json >"$work/genesis.json"
chmod 644 "$work/genesis.json"
pw=$(openssl rand -hex 16); token=$(openssl rand -hex 32); audit_token=$(openssl rand -hex 32)
(cd bridge-service && ./gradlew bootJar --console=plain) >"$work/bridge-build.log" 2>&1 &
build_bridge=$!
pids+=("$build_bridge")
(cd core-banking-simulator && ./gradlew bootJar --console=plain) >"$work/bank-build.log" 2>&1 &
build_bank=$!
pids+=("$build_bank")
startdb() {
  local name=$1 publish=$2
  docker run -d --name "$name" -p "127.0.0.1:$publish:5432" -e POSTGRES_USER=wusd -e POSTGRES_DB=wusd -e POSTGRES_PASSWORD="$pw" postgres:17-alpine >/dev/null
  containers+=("$name")
}

# Start only the containers owned by this run, bound to host loopback.
startdb "$bridge_db" "$dbp"
startdb "$bank_db" "$bankp"
docker run -d --name "$kafka" -p "127.0.0.1:$kp:9092" \
  -e KAFKA_NODE_ID=1 -e KAFKA_PROCESS_ROLES=broker,controller \
  -e KAFKA_LISTENERS=PLAINTEXT://0.0.0.0:9092,CONTROLLER://0.0.0.0:9093,INTERNAL://0.0.0.0:29092 \
  -e KAFKA_ADVERTISED_LISTENERS="PLAINTEXT://127.0.0.1:$kp,INTERNAL://127.0.0.1:29092" \
  -e KAFKA_LISTENER_SECURITY_PROTOCOL_MAP=PLAINTEXT:PLAINTEXT,CONTROLLER:PLAINTEXT,INTERNAL:PLAINTEXT \
  -e KAFKA_CONTROLLER_QUORUM_VOTERS=1@localhost:9093 -e KAFKA_CONTROLLER_LISTENER_NAMES=CONTROLLER \
  -e KAFKA_INTER_BROKER_LISTENER_NAME=PLAINTEXT -e KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR=1 \
  -e KAFKA_TRANSACTION_STATE_LOG_MIN_ISR=1 -e KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR=1 \
  -e KAFKA_GROUP_INITIAL_REBALANCE_DELAY_MS=0 -e KAFKA_AUTO_CREATE_TOPICS_ENABLE=false \
  apache/kafka:4.1.1 >/dev/null
containers+=("$kafka")
docker create --name "$besu" -p "127.0.0.1:$rp:8545" hyperledger/besu:26.11.1 \
  --genesis-file=/tmp/e2e-genesis.json --node-private-key-file=/tmp/e2e-node.key \
  --rpc-http-enabled=true --rpc-http-host=0.0.0.0 --rpc-http-api=ETH,NET,WEB3 \
  --host-allowlist=localhost,127.0.0.1 --min-gas-price=0 --discovery-enabled=false >/dev/null
containers+=("$besu")
docker cp "$work/genesis.json" "$besu":/tmp/e2e-genesis.json
docker cp "$work/node.key" "$besu":/tmp/e2e-node.key
docker start "$besu" >/dev/null
blocks() { local n; n=$(cast block-number --rpc-url "$rpc") && [[ "$n" -gt 0 ]]; }
wait_for Besu-producing-blocks blocks
echo "Besu chain: $(cast chain-id --rpc-url "$rpc")"
[[ $(cast chain-id --rpc-url "$rpc") == 1337 ]]
(cd contracts && forge create src/WUSD.sol:WUSD --rpc-url "$rpc" --private-key "$key" --legacy --broadcast --json --constructor-args "$wallet" "$wallet") >"$work/deploy.json" 2>"$work/deploy.log"
contract=$(jq -er '.deployedTo | ascii_downcase' "$work/deploy.json")
deploy_tx=$(jq -er '.transactionHash' "$work/deploy.json")
deploy_block=$(cast receipt "$deploy_tx" blockNumber --rpc-url "$rpc")
echo "wUSD deployed: $contract (block $deploy_block)"
wait_for bridge-database docker exec "$bridge_db" pg_isready -U wusd -d wusd
wait_for banking-database docker exec "$bank_db" pg_isready -U wusd -d wusd
wait_for Kafka timeout 15s docker exec "$kafka" /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:29092 --list
docker exec "$kafka" /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:29092 --create --if-not-exists --topic fiat.deposited.v1 --partitions 2 --replication-factor 1
wait "$build_bridge"
wait "$build_bank"
pids=()
jdbc_bridge="jdbc:postgresql://127.0.0.1:$dbp/wusd"; jdbc_bank="jdbc:postgresql://127.0.0.1:$bankp/wusd"
# Use explicit local settings instead of inheriting Spring profiles or live credentials.
env -i PATH="$PATH" HOME="$HOME" \
  BANK_PORT="$bp" BANK_DB_URL="$jdbc_bank" BANK_DB_USER=wusd BANK_DB_PASSWORD="$pw" \
  BANK_KAFKA_BOOTSTRAP="127.0.0.1:$kp" BANK_OUTBOX_ENABLED=true \
  BANK_CHAIN_ID=1337 BANK_CONTRACT_ADDRESS="$contract" \
  BANK_OPERATION_TOKEN="$token" BANK_AUDIT_TOKEN="$audit_token" \
  java -Xmx512m -jar core-banking-simulator/build/libs/core-banking-simulator-0.0.1-SNAPSHOT.jar >"$work/bank.log" 2>&1 &
pids+=("$!")

env -i PATH="$PATH" HOME="$HOME" \
  SERVER_PORT="$ap" DB_URL="$jdbc_bridge" DB_USER=wusd DB_PASSWORD="$pw" \
  KAFKA_BOOTSTRAP_SERVERS="127.0.0.1:$kp" WUSD_BESU_RPC_URL="$rpc" \
  WUSD_MINT_SIGNER="$wallet" WUSD_MINT_CONTRACT="$contract" \
  WUSD_BURN_CONTRACT="$contract" WUSD_BURN_DEPLOYMENT_BLOCK="$deploy_block" \
  WUSD_CORE_BANKING_URL="$bank" WUSD_CORE_BANKING_PAYOUT_URL="$bank/api/v1/fiat-payouts/" \
  WUSD_CORE_BANKING_OPERATION_TOKEN="$token" WUSD_CLUSTER_WORKERS_ENABLED=true \
  WUSD_CLUSTER_WORKERS_PRIVATE_KEY="$key" \
  java -Xmx768m -jar bridge-service/build/libs/bridge-service-0.0.1-SNAPSHOT.jar >"$work/bridge.log" 2>&1 &
pids+=("$!")

healthy() { curl -fsS --max-time 3 "$1/actuator/health" | jq -e '.status == "UP"'; }
wait_for bank-service healthy "$bank"
wait_for bridge-service healthy "$bridge"
# Seed the fresh bridge database from this deployment before accepting deposits.
init_nonce=$(cast nonce "$wallet" --block pending --rpc-url "$rpc")
[[ "$init_nonce" =~ ^[0-9]+$ && "$deploy_block" =~ ^[0-9]+$ ]]
docker exec -i "$bridge_db" psql -X -v ON_ERROR_STOP=1 -U wusd -d wusd >"$work/cursor-init.txt" <<SQL
INSERT INTO signer_nonce_cursor (chain_id,signer_address,next_nonce) VALUES (1337,'$wallet',$init_nonce);
INSERT INTO burn_scan_cursor (chain_id,contract_address,deployment_block,next_block) VALUES (1337,'$contract',$deploy_block,$deploy_block);
SQL
echo "Initialized signer nonce $init_nonce and burn cursor at block $deploy_block"
deposit="e2e-$(basename "$work" | cut -d. -f2)"
amount=2500000
burn_id="0x$(openssl rand -hex 32)"
payout="0x$(openssl rand -hex 32)"
deposit_data=$(jq -nc --arg id "$deposit" --arg wallet "$wallet" '{depositId:$id,userId:"e2e-user",walletAddress:$wallet,amount:2.5,currency:"USD"}')
bank_post() { curl -fsS --max-time 10 -H "Authorization: Bearer $token" -H 'Content-Type: application/json' --data "$2" "$bank/$1"; }
bank_post api/v1/fiat-deposits "$deposit_data" >"$work/deposit.json"
jq -e '.amountUnits == "2500000"' "$work/deposit.json" >/dev/null
echo "Bank accepted simulated USD 2.50"
key_id=$(jq -er '.eventKey' "$work/deposit.json")
sql() { local container=$1; shift; docker exec "$container" psql -XAt -v ON_ERROR_STOP=1 -U wusd -d wusd -c "$1"; }
minted() {
  local n notice state
  n=$(cast call "$contract" 'balanceOf(address)(uint256)' "$wallet" --rpc-url "$rpc") || return 1
  notice=$(sql "$bank_db" "select count(*) from bank_mint_settlement_notice where deposit_id='$deposit'") || return 1
  state=$(sql "$bridge_db" "select status from core_banking_settlement_notice where deposit_id='$deposit'") || return 1
  [[ "${n%% *}" == "$amount" && "$notice" == 1 && "$state" == ACKED ]]
}
wait_for mint-and-bank-settlement minted
cast call "$contract" 'mintRecord(bytes32)(address,uint256,bool)' "$key_id" --rpc-url "$rpc" >"$work/mint-record.txt"
echo "Mint verified on Besu and settlement acknowledged by banking"
# The bank and bridge each need a matching authorization before the burn.
authorization=$(jq -nc --arg burn "$burn_id" --arg ref "$payout" --arg wallet "$wallet" --argjson amount "$amount" '{burnId:$burn,payoutReference:$ref,wallet:$wallet,amountUnits:$amount}')
bank_post api/v1/payout-authorizations "$authorization"
sql "$bridge_db" "insert into redemption_authorization(chain_id,contract_address,payout_reference,wallet_address,amount_units,bank_destination_token) values(1337,'$contract','$payout','$wallet',$amount,'e2e-destination');" >"$work/redemption-fixture.txt"
echo "Matching redemption authorization recorded on both sides"
cast send "$contract" 'requestBurn(bytes32,bytes32,uint256)' "$burn_id" "$payout" "$amount" --rpc-url "$rpc" --private-key "$key" --legacy --json >"$work/burn-receipt.json"
jq -e '.status == "0x1" or .status == "0x01"' "$work/burn-receipt.json" >/dev/null
paid() {
  local ledger state
  ledger=$(sql "$bank_db" "select count(*) from bank_ledger_entry where posting_kind='BURN_PAYOUT_DEBIT' and amount_units=$amount and payout_reference='$payout'") || return 1
  state=$(sql "$bridge_db" "select status from fiat_payout_obligation") || return 1
  [[ "$ledger" == 1 && "$state" == ACKED ]]
}
wait_for payout-and-ledger paid
balance=$(cast call "$contract" 'balanceOf(address)(uint256)' "$wallet" --rpc-url "$rpc")
supply=$(cast call "$contract" 'totalSupply()(uint256)' --rpc-url "$rpc")
[[ "${balance%% *}" == 0 && "${supply%% *}" == 0 ]]
{
  echo "Deposit $deposit: USD 2.50"
  echo "Contract $contract; mint 2500000 units"
  echo "Burn transaction $(jq -r .transactionHash "$work/burn-receipt.json")"
  echo "Final token balance $balance; total supply $supply"
  echo "Bank postings:"
  sql "$bank_db" "select posting_kind,amount_units,count(*) from bank_ledger_entry group by posting_kind,amount_units order by posting_kind"
  echo "Bridge payout:"
  sql "$bridge_db" "select status,amount_units from fiat_payout_obligation"
} | tee "$work/summary.txt"
