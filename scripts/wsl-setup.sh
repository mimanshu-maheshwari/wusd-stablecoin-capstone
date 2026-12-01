#!/usr/bin/env bash
# Recreate local development dependencies in a NEW WSL checkout.
# Does not copy or commit Docker volumes, validator keys, or blockchain state.
set -Eeuo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
NETWORK_DIR="$ROOT/infrastructure/besu/besu-test-network"
OZ_REF="${WUSD_OZ_REF:-v5.4.0}"
FORGE_STD_REF="${WUSD_FORGE_STD_REF:-}"
GENERATE_BESU=0
START_BESU=0
START_INFRA=0

usage() {
  cat <<'USAGE'
Usage: bash scripts/wsl-setup.sh [--generate-besu] [--start-besu] [--start-infra]

Default: check prerequisites, recreate absent Foundry dependencies, and run
         Foundry + Gradle builds. It NEVER replaces an existing Besu network.
--generate-besu  Generate a NEW QBFT quickstart under the ignored path
--start-besu     Start an existing/generated QBFT network (implies generate)
--start-infra    Start existing PostgreSQL/Kafka Docker Compose services

Optional pin overrides:
  WUSD_OZ_REF=v5.4.0
  WUSD_FORGE_STD_REF=<git-tag-or-commit>  # strongly recommended

This script is DEV-ONLY. It does not migrate existing chain/DB volumes.
USAGE
}
for arg in "$@"; do
  case "$arg" in
    --generate-besu) GENERATE_BESU=1 ;;
    --start-besu) GENERATE_BESU=1; START_BESU=1 ;;
    --start-infra) START_INFRA=1 ;;
    -h|--help) usage; exit 0 ;;
    *) printf 'Unknown argument: %s\n' "$arg" >&2; usage >&2; exit 2 ;;
  esac
done

require() { command -v "$1" >/dev/null || { printf 'Missing prerequisite: %s\n' "$1" >&2; exit 1; }; }
for cmd in git docker node npm npx forge java curl; do require "$cmd"; done
docker info >/dev/null || { echo 'Docker daemon unavailable: enable Docker Desktop WSL integration or Linux Docker Engine.' >&2; exit 1; }
docker compose version >/dev/null || { echo 'Docker Compose v2 is required.' >&2; exit 1; }
[[ -f "$ROOT/contracts/foundry.toml" ]] || { echo 'Missing contracts/foundry.toml (commit it before switching).' >&2; exit 1; }
[[ -f "$ROOT/bridge-service/gradlew" ]] || { echo 'Missing Linux Gradle wrapper.' >&2; exit 1; }

# Foundry dependencies are intentionally downloaded on WSL, not committed as volumes.
# If legitimate Git submodules are registered, restore those first.
if [[ -f "$ROOT/.gitmodules" || -f "$ROOT/contracts/.gitmodules" ]]; then
  (cd "$ROOT" && git submodule update --init --recursive)
fi
mkdir -p "$ROOT/contracts/lib"
if [[ ! -f "$ROOT/contracts/lib/openzeppelin-contracts/contracts/token/ERC20/ERC20.sol" ]]; then
  if [[ -e "$ROOT/contracts/lib/openzeppelin-contracts" ]]; then
    echo 'Found incomplete contracts/lib/openzeppelin-contracts; move it aside manually.' >&2; exit 1
  fi
  git clone --depth 1 --branch "$OZ_REF" https://github.com/OpenZeppelin/openzeppelin-contracts.git "$ROOT/contracts/lib/openzeppelin-contracts"
fi
if [[ ! -f "$ROOT/contracts/lib/forge-std/src/Test.sol" ]]; then
  if [[ -e "$ROOT/contracts/lib/forge-std" ]]; then
    echo 'Found incomplete contracts/lib/forge-std; move it aside manually.' >&2; exit 1
  fi
  git clone https://github.com/foundry-rs/forge-std.git "$ROOT/contracts/lib/forge-std"
  if [[ -n "$FORGE_STD_REF" ]]; then
    git -C "$ROOT/contracts/lib/forge-std" checkout "$FORGE_STD_REF"
  else
    echo 'WARNING: forge-std is not pinned. Set WUSD_FORGE_STD_REF to your tested commit for exact reproduction.' >&2
  fi
fi
printf 'Foundry dependency versions:\n'
for dir in openzeppelin-contracts forge-std; do
  printf '  %-23s %s\n' "$dir" "$(git -C "$ROOT/contracts/lib/$dir" rev-parse HEAD 2>/dev/null || echo 'unavailable')"
done

if ((GENERATE_BESU)); then
  require npx
  mkdir -p "$ROOT/infrastructure/besu"
  if [[ -e "$NETWORK_DIR" ]]; then
    echo "Existing Besu network left untouched: $NETWORK_DIR"
  else
    echo 'Generating a fresh DEV chain. Old contract addresses, receipts and nonce journals do not carry over.'
    (cd "$ROOT" && npx --yes @consensys/besu-dev-quickstart --networkType private --outputPath ./infrastructure/besu/besu-test-network --otel false --chainlens false)
  fi
fi

if ((START_INFRA)); then
  COMPOSE="$ROOT/infrastructure/docker/compose.yaml"
  [[ -f "$COMPOSE" ]] || { echo "Cannot find $COMPOSE; adjust compose path for your repository." >&2; exit 1; }
  docker compose -f "$COMPOSE" up -d
fi
if ((START_BESU)); then
  [[ -f "$NETWORK_DIR/run.sh" ]] || { echo 'Missing generated run.sh' >&2; exit 1; }
  (cd "$NETWORK_DIR" && bash ./run.sh)
fi

(cd "$ROOT/contracts" && forge build && forge test -vv)
(cd "$ROOT/bridge-service" && bash ./gradlew --version)
cat <<'NEXT'

Setup completed (or existing local state preserved).
Next:
  source scripts/wusd-dev.sh
  wusd-rpc eth_chainId
  cd bridge-service && ./gradlew clean test

Do NOT reuse the previous signer nonce cursor against a freshly regenerated chain.
Set fresh local deployment addresses only after checking chain ID and contract code.
NEXT
