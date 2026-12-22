#!/usr/bin/env fish

if test (count $argv) -ne 1
    echo "Usage: fish performance/scripts/collect-observability.fish <output-directory>" >&2
    exit 1
end

set -l output $argv[1]

mkdir -p "$output"; or exit 1

if not set -q PROMETHEUS_URL
    set -gx PROMETHEUS_URL http://127.0.0.1:19090
end

git rev-parse HEAD >"$output/git-commit.txt"

date -u +%FT%TZ >"$output/collected-at.txt"

kubectl -n wusd get pods -o wide >"$output/pods.txt"

set -l queries \
    up \
    wusd_ledger_sample_success \
    wusd_ledger_mint_backlog \
    wusd_ledger_mint_verified_5m \
    wusd_ledger_payout_acknowledged_5m \
    wusd_ledger_bank_deposits_posted_5m \
    wusd_ledger_mint_oldest_age_seconds \
    wusd_ledger_audit_latest_pass \
    wusd_ledger_audit_latest_blocked \
    wusd_executor_in_flight \
    hikaricp_connections_pending \
    kafka_consumergroup_lag \
    wusd_ledger_last_success_timestamp_seconds

set -l index 0

for query in $queries
    set index (math $index + 1)
    set -l name (printf "%02d" $index)

    printf "%s\n" "$query" >"$output/$name.query.txt"

    if not curl -fsSG --max-time 10 "$PROMETHEUS_URL/api/v1/query" --data-urlencode "query=$query" >"$output/$name.json"
        rm -f "$output/$name.json"
        echo "UNAVAILABLE: $query" >&2
    end
end

echo "Observability report saved to $output"
