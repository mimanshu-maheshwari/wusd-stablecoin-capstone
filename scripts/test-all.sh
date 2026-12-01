#!/usr/bin/env bash
# Full local regression and environment audit for wusd-stablecoin-capstone.
# No blockchain transactions, volume deletion or DB resets are performed.
set -uo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
REPORT_DIR="$ROOT/test-reports/audit-$(date +%Y%m%d-%H%M%S)"
mkdir -p "$REPORT_DIR"
SUMMARY="$REPORT_DIR/summary.tsv"
printf 'check\tresult\tlog\n' > "$SUMMARY"
FAIL=0
SKIP=0
pass() { printf '%s\tPASS\t%s\n' "$1" "$2" >> "$SUMMARY"; echo "PASS: $1"; }
fail() { printf '%s\tFAIL\t%s\n' "$1" "$2" >> "$SUMMARY"; echo "FAIL: $1 (see $2)"; FAIL=$((FAIL+1)); }
skip() { printf '%s\tSKIP\t%s\n' "$1" "$2" >> "$SUMMARY"; echo "SKIP: $1 ($2)"; SKIP=$((SKIP+1)); }
runcheck() {
  local name="$1" log="$2"; shift 2
  if ( "$@" ) > "$REPORT_DIR/$log" 2>&1; then pass "$name" "$log"; else fail "$name" "$log"; fi
}
check_command() { if command -v "$1" >/dev/null 2>&1; then pass "tool:$1" "$(command -v "$1")"; else skip "tool:$1" 'not installed'; fi; }
for t in git java bash docker forge node npm curl; do check_command "$t"; done
runcheck 'git-status' 'git-status.log' git -C "$ROOT" status --short
runcheck 'tracked-artifacts' 'tracked-artifacts.log' bash -c 'cd "$1"; git ls-files | grep -E "(^|/)(\.env$|id_rsa$|keyfile$|keystore/|node-data/|data/|out/|cache/|build/)" && exit 1 || exit 0' _ "$ROOT"
if [[ -d "$ROOT/scripts" ]]; then
  while IFS= read -r -d '' f; do
    name="shell:$(basename "$f")"
    runcheck "$name" "shell-$(basename "$f").log" bash -n "$f"
  done < <(find "$ROOT/scripts" -name '*.sh' -type f -print0)
else skip 'shell-scripts' 'scripts directory absent'; fi
if [[ -x "$ROOT/bridge-service/gradlew" || -f "$ROOT/bridge-service/gradlew" ]]; then
  runcheck 'gradle-version' 'gradle-version.log' bash -c 'cd "$1" && bash ./gradlew --version' _ "$ROOT/bridge-service"
  runcheck 'gradle-all-tests' 'gradle-tests.log' bash -c 'cd "$1" && bash ./gradlew clean test --no-daemon --stacktrace' _ "$ROOT/bridge-service"
  if [[ -d "$ROOT/bridge-service/build/test-results/test" ]]; then
    find "$ROOT/bridge-service/build/test-results/test" -name 'TEST-*.xml' -type f -exec cp --parents {} "$REPORT_DIR" \; 2>/dev/null || true
  fi
else skip 'gradle-all-tests' 'bridge-service/gradlew absent'; fi
if [[ -f "$ROOT/contracts/foundry.toml" ]]; then
  if command -v forge >/dev/null 2>&1; then
    runcheck 'foundry-build' 'foundry-build.log' bash -c 'cd "$1" && forge build' _ "$ROOT/contracts"
    runcheck 'foundry-tests' 'foundry-tests.log' bash -c 'cd "$1" && forge test -vv' _ "$ROOT/contracts"
  else skip 'foundry-build-tests' 'forge not installed'; fi
else skip 'foundry-build-tests' 'contracts/foundry.toml absent'; fi
if command -v docker >/dev/null 2>&1; then
  if docker info >/dev/null 2>&1; then
    pass 'docker-daemon' 'reachable'
    if [[ -f "$ROOT/infrastructure/docker/compose.yaml" ]]; then
      runcheck 'docker-compose-config' 'docker-compose-config.log' docker compose -f "$ROOT/infrastructure/docker/compose.yaml" config -q
    elif [[ -f "$ROOT/infrastructure/docker/docker-compose.yml" ]]; then
      runcheck 'docker-compose-config' 'docker-compose-config.log' docker compose -f "$ROOT/infrastructure/docker/docker-compose.yml" config -q
    else skip 'docker-compose-config' 'no recognized compose file'; fi
  else skip 'docker-daemon' 'daemon unreachable'; fi
else skip 'docker-daemon' 'docker not installed'; fi
if [[ -n "${WUSD_BESU_RPC_URL:-}" ]] && command -v curl >/dev/null 2>&1; then
  runcheck 'besu-readonly-rpc' 'besu-rpc.log' curl --fail-with-body -sS --max-time 6 -H 'Content-Type: application/json' -d '{"jsonrpc":"2.0","id":1,"method":"eth_chainId","params":[]}' "$WUSD_BESU_RPC_URL"
else skip 'besu-readonly-rpc' 'set WUSD_BESU_RPC_URL to check endpoint'; fi
printf '\nAudit: %s\n' "$REPORT_DIR"
column -s $'\t' -t "$SUMMARY" 2>/dev/null || cat "$SUMMARY"
if (( FAIL > 0 )); then echo "FAILED CHECKS: $FAIL (SKIPPED: $SKIP)"; exit 1; fi
echo "No executed checks failed. SKIPPED: $SKIP. Review skipped checks before calling the environment fully tested."
