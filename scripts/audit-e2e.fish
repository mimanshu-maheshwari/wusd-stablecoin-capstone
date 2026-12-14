#!/usr/bin/env fish

for variable in \
    BANK_AUDIT_TOKEN \
    BANK_CHAIN_ID \
    BANK_CONTRACT_ADDRESS \
    WUSD_AUDIT_BESU_RPC_URL \
    WUSD_AUDIT_DEPLOYMENT_BLOCK

    if not set -q $variable
        echo "Missing environment variable: $variable"
        exit 1
    end
end

set root (realpath (dirname (status filename))/..)

set -gx WUSD_AUDIT_ENABLED true
set -gx WUSD_AUDIT_RUN_ONCE true

set -gx WUSD_AUDIT_BANK_URL \
    http://localhost:8090

set -gx WUSD_AUDIT_BANK_TOKEN \
    $BANK_AUDIT_TOKEN

set -gx WUSD_AUDIT_CHAIN_ID \
    $BANK_CHAIN_ID

set -gx WUSD_AUDIT_CONTRACT \
    $BANK_CONTRACT_ADDRESS

set -gx WUSD_AUDIT_SAFETY_DEPTH 2

set -gx WUSD_AUDIT_MINT_SLA_SECONDS 300

set -gx WUSD_AUDIT_BURN_SLA_SECONDS 300

if not set -q WUSD_AUDIT_AS_OF

    set -gx WUSD_AUDIT_AS_OF \
        (date -u -d '30 seconds ago' \
            +%Y-%m-%dT%H:%M:%SZ)
end

echo "Checking Core Banking health"

curl -fsS \
    http://localhost:8090/actuator/health \
    | jq -e '.status == "UP"'

if contains -- 1 $pipestatus
    exit 1
end

echo "Checking Besu chain ID"

set actual_chain \
    (cast chain-id \
        --rpc-url $WUSD_AUDIT_BESU_RPC_URL)

if test "$actual_chain" != "$BANK_CHAIN_ID"
    echo "Unexpected Besu chain ID"
    exit 1
end

echo "Checking deployed contract"

set bytecode \
    (cast code \
        $BANK_CONTRACT_ADDRESS \
        --rpc-url $WUSD_AUDIT_BESU_RPC_URL)

if test -z "$bytecode"
    echo "Contract RPC lookup failed"
    exit 1
end

if test "$bytecode" = "0x"
    echo "Contract not deployed"
    exit 1
end

echo "Audit cutoff: $WUSD_AUDIT_AS_OF"

set before_count \
    (docker exec wusd-postgres \
        psql -U wusd -d wusd -Atc \
        "SELECT count(*) FROM wusd_audit_run;")

if test $status -ne 0
    exit 1
end

cd "$root/bridge-service"

echo "Starting one-time bridge audit"

./gradlew bootRun --args="\
--spring.main.web-application-type=none \
--spring.kafka.listener.auto-startup=false \
--wusd.outbox.worker.enabled=false \
--wusd.core-banking.notifier.enabled=false \
--wusd.burn.indexer.enabled=false \
--wusd.burn.payout.enabled=false"

set audit_exit $status

if test $audit_exit -ne 0
    echo "Audit application execution failed"
    exit $audit_exit
end

set after_count \
    (docker exec wusd-postgres \
        psql -U wusd -d wusd -Atc \
        "SELECT count(*) FROM wusd_audit_run;")

if test $status -ne 0
    exit 1
end

if test "$after_count" -ne (math "$before_count + 1")
    echo "Expected exactly one new audit run"
    exit 1
end

docker exec wusd-postgres \
    psql -U wusd -d wusd \
    -c "
        SELECT
            run_id,
            state,
            cutoff_at,
            bank_mint_units,
            chain_mint_units,
            bank_burn_units,
            chain_burn_units,
            finding_count
        FROM wusd_audit_run
        ORDER BY cutoff_at DESC;
    "

set result \
    (docker exec wusd-postgres \
        psql -U wusd -d wusd -Atc "
            SELECT state
            FROM wusd_audit_run
            WHERE cutoff_at =
                '$WUSD_AUDIT_AS_OF'::timestamptz
              AND chain_id = $BANK_CHAIN_ID
              AND contract_address =
                  '$BANK_CONTRACT_ADDRESS';
        ")

if test (count $result) -ne 1
    echo "Cannot uniquely identify audit result"
    exit 1
end

if test "$result" != "PASS"
    echo "Audit did not pass: $result"
    exit 2
end

echo "INDEPENDENT AUDIT PASSED"
