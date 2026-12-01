#!/usr/bin/env bash
# Source from monorepo root: source scripts/wusd-dev.sh
_wusd_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
wusd-help() {
  printf '%s\n' 'wusd-infra-up        start existing Kafka/PostgreSQL compose' 'wusd-infra-down      stop (preserve volumes)' 'wusd-test            Java test suite' 'wusd-forge-test      Solidity test suite' 'wusd-rpc METHOD [JSON_PARAMS_ARRAY]' 'wusd-psql SQL        local development PostgreSQL query';
}
wusd-infra-up() { docker compose -f "$_wusd_root/infrastructure/docker/compose.yaml" up -d; }
wusd-infra-down() { docker compose -f "$_wusd_root/infrastructure/docker/compose.yaml" down; }
wusd-test() { (cd "$_wusd_root/bridge-service" && ./gradlew test "$@"); }
wusd-forge-test() { (cd "$_wusd_root/contracts" && forge test -vv "$@"); }
wusd-rpc() {
  local method="${1:?usage: wusd-rpc METHOD [JSON_PARAMETERS_ARRAY]}" params="${2:-[]}" url="${WUSD_BESU_RPC_URL:-http://localhost:8545}" response
  command -v jq >/dev/null || { echo 'jq required: sudo apt install jq' >&2; return 1; }
  response="$(curl --silent --show-error --fail-with-body --connect-timeout 2 --max-time 12 -H 'Content-Type: application/json' -d "$(jq -nc --arg method "$method" --argjson params "$params" '{jsonrpc:"2.0",id:1,method:$method,params:$params}')" "$url")" || return 1
  if jq -e 'has("error")' >/dev/null <<<"$response"; then jq '.error' <<<"$response" >&2; return 1; fi
  jq '.result' <<<"$response"
}
wusd-psql() {
  local sql="${1:?usage: wusd-psql 'SELECT ...'}"
  docker exec "${WUSD_POSTGRES_CONTAINER:-wusd-postgres}" psql -U "${WUSD_POSTGRES_USER:-wusd}" -d "${WUSD_POSTGRES_DB:-wusd}" -c "$sql"
}
