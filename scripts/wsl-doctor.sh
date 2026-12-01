#!/usr/bin/env bash
set -uo pipefail
check() { local label="$1"; shift; printf '%-25s' "$label"; "$@" >/dev/null 2>&1 && echo OK || echo 'MISSING / NOT READY'; }
check 'Git' git --version
check 'Java 25 (check version)' java -version
check 'Docker daemon' docker info
check 'Docker compose' docker compose version
check 'Foundry forge' forge --version
check 'Foundry cast' cast --version
check 'Node.js' node --version
check 'curl' curl --version
check 'jq' jq --version
check 'Gradle wrapper' test -f bridge-service/gradlew
check 'Contract file' test -f contracts/src/WUSD.sol
echo 'Inspect java -version manually: this project requires Java 25.'
