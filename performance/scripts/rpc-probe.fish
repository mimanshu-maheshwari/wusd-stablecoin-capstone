#!/usr/bin/env fish

if not set -q BESU_RPC_URL
    set -gx BESU_RPC_URL http://localhost:8545
end

function rpc --argument-names method params
    set -l body (jq -cn --arg method "$method" --argjson params "$params" \
        '{jsonrpc:"2.0",id:1,method:$method,params:$params}')

    set -l response (curl -fsS --connect-timeout 2 --max-time 7 \
        -H 'Content-Type: application/json' \
        -d "$body" "$BESU_RPC_URL")

    if test $status -ne 0
        echo "RPC transport failed: $method" >&2
        return 1
    end

    echo "$response" | jq -e 'if .error then error(.error | tostring) else .result end'
end

echo '=== Chain ID ==='
rpc eth_chainId '[]'; or exit 1

echo '=== Block number ==='
rpc eth_blockNumber '[]'; or exit 1

echo '=== Latest block ==='
rpc eth_getBlockByNumber '["latest",false]'; or exit 1

echo '=== Pending transaction count ==='
rpc eth_getBlockTransactionCountByNumber '["pending"]'

echo '=== Transaction pool statistics, if enabled ==='
rpc txpool_besuStatistics '[]'
