// SPDX-License-Identifier: MIT
pragma solidity ^0.8.24;

import {AccessControl} from "../lib/openzeppelin-contracts/contracts/access/AccessControl.sol";
import {ERC20} from "../lib/openzeppelin-contracts/contracts/token/ERC20/ERC20.sol";

contract WUSD is ERC20, AccessControl {
    bytes32 public constant MINTER_ROLE = keccak256("MINTER_ROLE");

    struct MintRecord {
        address recipient;
        uint256 amount;
        bool processed;
    }

    mapping(bytes32 => MintRecord) private _mintRecords;

    error InvalidDepositKey();
    error InvalidRecipient();
    error InvalidAmount();
    error DepositAlreadyMinted(bytes32 depositKey);

    event MintSettled(bytes32 indexed depositKey, address indexed recipient, uint256 amount);

    constructor(address administrator, address initialMinter) ERC20("Wrapped USD", "wUSD") {
        if (administrator == address(0)) {
            revert InvalidRecipient();
        }

        if (initialMinter == address(0)) {
            revert InvalidRecipient();
        }

        _grantRole(DEFAULT_ADMIN_ROLE, administrator);

        _grantRole(MINTER_ROLE, initialMinter);
    }

    function decimals() public pure override returns (uint8) {
        return 6;
    }

    function mintOnce(bytes32 depositKey, address recipient, uint256 amount) external onlyRole(MINTER_ROLE) {
        if (depositKey == bytes32(0)) {
            revert InvalidDepositKey();
        }

        if (recipient == address(0)) {
            revert InvalidRecipient();
        }

        if (amount == 0) {
            revert InvalidAmount();
        }

        if (_mintRecords[depositKey].processed) {
            revert DepositAlreadyMinted(depositKey);
        }

        _mintRecords[depositKey] = MintRecord({recipient: recipient, amount: amount, processed: true});

        _mint(recipient, amount);

        emit MintSettled(depositKey, recipient, amount);
    }

    function mintRecord(bytes32 depositKey) external view returns (address recipient, uint256 amount, bool processed) {
        MintRecord storage record = _mintRecords[depositKey];
        return (record.recipient, record.amount, record.processed);
    }
}

