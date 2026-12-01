
# Source from the repository root:
# source scripts/wusd.fish

set -gx WUSD_PROJECT_ROOT (pwd)

set -gx WUSD_BESU_RPC_URL http://localhost:8545
set -gx WUSD_MINT_CHAIN_ID 1337

# Project-local secrets and deployment values.
if test -f "$WUSD_PROJECT_ROOT/.env"
    while read -l line
        if string match -qr '^[A-Za-z_][A-Za-z0-9_]*=' -- "$line"
            set -l parts (string split -m1 '=' -- "$line")
            set -gx $parts[1] $parts[2]
        end
    end < "$WUSD_PROJECT_ROOT/.env"
end

source "$WUSD_PROJECT_ROOT/scripts/wusd-rpc.fish"

echo "wUSD development environment loaded."
