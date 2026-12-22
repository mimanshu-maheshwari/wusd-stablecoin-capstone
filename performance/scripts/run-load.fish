#!/usr/bin/env fish

if test (count $argv) -ne 1
    echo 'Usage: fish performance/scripts/run-load.fish <profile>' >&2
    exit 1
end

set -l profile $argv[1]
set -l allowed smoke warmup baseline moderate burst sustained degradation

if not contains -- $profile $allowed
    echo "Unknown profile: $profile" >&2
    exit 1
end

if not set -q CONFIRM_DISPOSABLE_ENV
    echo 'Set CONFIRM_DISPOSABLE_ENV=yes for a disposable environment' >&2
    exit 1
end

if test "$CONFIRM_DISPOSABLE_ENV" != yes
    echo 'Disposable environment confirmation is required' >&2
    exit 1
end

if not command -q k6
    echo 'k6 is not installed' >&2
    exit 1
end

set -l root (git rev-parse --show-toplevel)
set -l stamp (date -u +%Y%m%dT%H%M%SZ)
set -l run_id "$profile-$stamp-"(random)
set -l result_dir "$root/performance/results/$run_id"

mkdir -p "$result_dir"; or exit 1

set -gx PROFILE $profile
set -gx RUN_ID $run_id

if not set -q BANK_URL
    set -gx BANK_URL http://localhost:8090
end

if not set -q BRIDGE_URL
    set -gx BRIDGE_URL http://localhost:8080
end

git -C "$root" rev-parse HEAD >"$result_dir/git-commit.txt"
git -C "$root" status --short >"$result_dir/git-status.txt"
git -C "$root" diff HEAD >"$result_dir/git-diff.patch"

java -version >"$result_dir/java-version.txt" 2>&1
k6 version >"$result_dir/k6-version.txt" 2>&1

printf '%s\n' "run_id=$run_id" "profile=$profile" "started_at="(date -u +%FT%TZ) >"$result_dir/run.txt"

curl -fsS --max-time 5 "$BANK_URL/actuator/health" >"$result_dir/bank-health-before.json"; or exit 1
curl -fsS --max-time 5 "$BRIDGE_URL/actuator/health" >"$result_dir/bridge-health-before.json"; or exit 1

k6 run \
    --summary-export "$result_dir/summary.json" \
    --out "json=$result_dir/raw-metrics.json" \
    "$root/performance/k6/deposits.js" 2>&1 | tee "$result_dir/k6.log"

set -l load_status $pipestatus[1]

printf '%s\n' "finished_at="(date -u +%FT%TZ) "k6_exit_code=$load_status" >>"$result_dir/run.txt"

curl -fsS --max-time 5 "$BANK_URL/actuator/health" >"$result_dir/bank-health-after.json"
curl -fsS --max-time 5 "$BRIDGE_URL/actuator/health" >"$result_dir/bridge-health-after.json"

echo "Run ID: $run_id"
echo "Results: $result_dir"

exit $load_status
