function wusd-rpc
    if test (count $argv) -lt 1
        echo "Usage: wusd-rpc METHOD [JSON_PARAMS]" >&2
        return 2
    end

    set -l method $argv[1]
    set -l params '[]'

    if test (count $argv) -ge 2
        set params $argv[2]
    end

    jq -n \
        --arg method "$method" \
        --argjson params "$params" \
        '{
            jsonrpc: "2.0",
            id: 1,
            method: $method,
            params: $params
        }' |
        curl --fail-with-body -sS \
            -H 'Content-Type: application/json' \
            --data-binary @- \
            "$WUSD_BESU_RPC_URL" |
        jq .
end