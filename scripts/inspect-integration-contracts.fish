#!/usr/bin/env fish

set root (realpath (dirname (status filename))/..)

cd "$root"

echo "========================================"
echo "Repository identity"
echo "========================================"

git remote -v
git branch --show-current
git rev-parse HEAD
git status --short

echo
echo "========================================"
echo "Gradle modules"
echo "========================================"

find . \
    -name build.gradle \
    -not -path '*/build/*' \
    -not -path '*/.gradle/*'

echo
echo "========================================"
echo "Kafka event contracts"
echo "========================================"

grep -R -n -A 30 \
    'record FiatDepositedEvent' \
    bridge-service/src/main/java

echo
echo "========================================"
echo "Deposit identity algorithm"
echo "========================================"

grep -R -n -A 20 \
    'String depositKey(' \
    bridge-service/src/main/java

echo
echo "========================================"
echo "Payout client"
echo "========================================"

grep -R -n -A 100 \
    'class CoreBankingPayoutClient' \
    bridge-service/src/main/java

echo
echo "========================================"
echo "Settlement notification contracts"
echo "========================================"

grep -R -n -E \
    'class .*Settlement|record .*Settlement|class .*Notifier' \
    bridge-service/src/main/java

echo
echo "========================================"
echo "Solidity contracts"
echo "========================================"

find contracts \
    -name WUSD.sol \
    -not -path '*/lib/*'

grep -R -n -A 15 \
    -E 'event MintSettled|event BurnRequested|function requestBurn|function mintOnce' \
    --include='WUSD.sol' \
    contracts

echo
echo "========================================"
echo "Docker configuration"
echo "========================================"

find infrastructure \
    -iname '*compose*' \
    -not -path '*/node_modules/*'

echo
echo "========================================"
echo "Bridge migrations"
echo "========================================"

find bridge-service/src/main/resources/db/migration \
    -type f \
    | sort -V

echo
echo "========================================"
echo "Bank migrations"
echo "========================================"

if test -d core-banking-simulator

    find core-banking-simulator/src/main/resources/db/migration \
        -type f \
        | sort -V

else
    echo "Bank module missing from checkout"
end

echo
echo "Inspection complete"
