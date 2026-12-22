# wUSD contract

[`src/WUSD.sol`](src/WUSD.sol) implements Wrapped USD (`wUSD`), an ERC-20 token with six decimals. One wUSD is 1,000,000 base units.

| Operation | Behavior |
| --- | --- |
| `mintOnce(depositKey, recipient, amount)` | Requires `MINTER_ROLE`. Mints once per deposit key, stores the recipient and amount, and emits `MintSettled`. A duplicate deposit key reverts. |
| `requestBurn(burnId, payoutReference, amount)` | Burns tokens from the caller's balance, stores the request, and emits `BurnRequested`. A duplicate burn ID reverts. |
| `mintRecord(depositKey)` and `burnRecord(burnId)` | Read the stored records, including whether the key or ID has been processed. |

The constructor assigns the default admin role to the administrator and the minter role to the initial minter. The payout reference links the burn to the bridge's off-chain payout flow. The bridge verifies the burn and the banking simulator records the simulated payout.

## Build and test

On a fresh WSL checkout, run `bash scripts/wsl-setup.sh` from the repository root to restore OpenZeppelin and forge-std under `contracts/lib/`. See the [WSL Development Handbook](../docs/WSL_DEVELOPMENT.md#12-bootstrap-script-and-dependency-versions) for prerequisites and dependency versions.

Once the dependencies are present, run these from `contracts/`:

```bash
forge build
forge test --match-path 'test/WUSD*.t.sol' -vv
```

The focused tests cover token precision, mint permissions, duplicate handling, burn records, and emitted events.

## Deploy to development Besu

Start the local Besu network using the [WSL handbook](../docs/WSL_DEVELOPMENT.md#6-besu-development-qbft-network). From `contracts/`, set `RPC_URL` to its RPC endpoint, `ADMIN` and `MINTER` to your development addresses, and use a funded Foundry keystore account named `wusd-dev-deployer`.

```bash
cast chain-id --rpc-url "$RPC_URL"
cast wallet address --account wusd-dev-deployer
```

Confirm the chain ID and deployer before broadcasting:

```bash
forge create src/WUSD.sol:WUSD \
  --rpc-url "$RPC_URL" \
  --account wusd-dev-deployer \
  --broadcast \
  --constructor-args "$ADMIN" "$MINTER"
```

Set `WUSD_ADDRESS` to the reported contract address and check its metadata:

```bash
cast call "$WUSD_ADDRESS" 'symbol()(string)' --rpc-url "$RPC_URL"
cast call "$WUSD_ADDRESS" 'decimals()(uint8)' --rpc-url "$RPC_URL"
```

Expect `wUSD` and `6`. Use the verified address and chain ID in the bridge's local configuration. Reconcile any unresolved journal entries before changing the contract address in an existing environment.
