// SPDX-License-Identifier: MIT
pragma solidity ^0.8.24;

import {Test} from "forge-std/Test.sol";
import {WUSD} from "../src/WUSD.sol";
import {IAccessControl} from "@openzeppelin/contracts/access/IAccessControl.sol";

contract WUSDTest is Test {
    WUSD internal token;

    address internal admin = makeAddr("admin");
    address internal minter = makeAddr("minter");
    address internal alice = makeAddr("alice");
    address internal bob = makeAddr("bob");
    address internal attacker = makeAddr("attacker");

    bytes32 internal constant DEPOSIT_A = keccak256(bytes("DEP-1001"));

    bytes32 internal constant DEPOSIT_B = keccak256(bytes("DEP-1002"));

    uint256 internal constant AMOUNT = 250_500_000;

    function setUp() public {
        token = new WUSD(admin, minter);
    }

    function testMetadataAndSixDecimals() public view {
        assertEq(token.name(), "Wrapped USD");
        assertEq(token.symbol(), "wUSD");
        assertEq(token.decimals(), 6);
        assertEq(token.totalSupply(), 0);
    }

    function testAuthorizedMint() public {
        vm.prank(minter);

        token.mintOnce(DEPOSIT_A, alice, AMOUNT);

        assertEq(token.balanceOf(alice), AMOUNT);
        assertEq(token.totalSupply(), AMOUNT);

        (address recipient, uint256 amount, bool processed) = token.mintRecord(DEPOSIT_A);

        assertEq(recipient, alice);
        assertEq(amount, AMOUNT);
        assertTrue(processed);
    }

    function testEmitsExactBusinessEvent() public {
        vm.expectEmit(true, true, false, true);

        emit WUSD.MintSettled(DEPOSIT_A, alice, AMOUNT);

        vm.prank(minter);

        token.mintOnce(DEPOSIT_A, alice, AMOUNT);
    }

    function testDuplicateSamePayloadReverts() public {
        vm.startPrank(minter);

        token.mintOnce(DEPOSIT_A, alice, AMOUNT);

        vm.expectRevert(abi.encodeWithSelector(WUSD.DepositAlreadyMinted.selector, DEPOSIT_A));

        token.mintOnce(DEPOSIT_A, alice, AMOUNT);

        vm.stopPrank();

        assertEq(token.totalSupply(), AMOUNT);
        assertEq(token.balanceOf(alice), AMOUNT);
    }

    function testDuplicateDifferentAmountReverts() public {
        vm.startPrank(minter);

        token.mintOnce(DEPOSIT_A, alice, AMOUNT);

        vm.expectRevert(abi.encodeWithSelector(WUSD.DepositAlreadyMinted.selector, DEPOSIT_A));

        token.mintOnce(DEPOSIT_A, alice, AMOUNT * 2);

        vm.stopPrank();

        assertEq(token.totalSupply(), AMOUNT);
    }

    function testDuplicateDifferentRecipientReverts() public {
        vm.startPrank(minter);

        token.mintOnce(DEPOSIT_A, alice, AMOUNT);

        vm.expectRevert(abi.encodeWithSelector(WUSD.DepositAlreadyMinted.selector, DEPOSIT_A));

        token.mintOnce(DEPOSIT_A, bob, AMOUNT);

        vm.stopPrank();

        assertEq(token.balanceOf(alice), AMOUNT);
        assertEq(token.balanceOf(bob), 0);
    }

    function testUnauthorizedMintReverts() public {
        vm.prank(attacker);

        vm.expectRevert();

        token.mintOnce(DEPOSIT_A, alice, AMOUNT);

        assertEq(token.totalSupply(), 0);
    }

    function testZeroDepositKeyReverts() public {
        vm.prank(minter);

        vm.expectRevert(WUSD.InvalidDepositKey.selector);

        token.mintOnce(bytes32(0), alice, AMOUNT);
    }

    function testZeroRecipientReverts() public {
        vm.prank(minter);

        vm.expectRevert(WUSD.InvalidRecipient.selector);

        token.mintOnce(DEPOSIT_A, address(0), AMOUNT);
    }

    function testZeroAmountReverts() public {
        vm.prank(minter);

        vm.expectRevert(WUSD.InvalidAmount.selector);

        token.mintOnce(DEPOSIT_A, alice, 0);
    }

    function testDifferentDepositsCanMint() public {
        vm.startPrank(minter);

        token.mintOnce(DEPOSIT_A, alice, AMOUNT);
        token.mintOnce(DEPOSIT_B, alice, AMOUNT);

        vm.stopPrank();

        assertEq(token.balanceOf(alice), 2 * AMOUNT);
        assertEq(token.totalSupply(), 2 * AMOUNT);
    }

    function testAdminCanRevokeMinter() public {
        // Resolve the role before setting the prank.
        bytes32 minterRole = token.MINTER_ROLE();

        // Admin revokes the minter's permission.
        vm.prank(admin);
        token.revokeRole(minterRole, minter);

        // Verify the permission was removed.
        assertFalse(token.hasRole(minterRole, minter));

        // The former minter must now be rejected.
        vm.expectRevert(
            abi.encodeWithSelector(IAccessControl.AccessControlUnauthorizedAccount.selector, minter, minterRole)
        );

        vm.prank(minter);
        token.mintOnce(DEPOSIT_A, alice, AMOUNT);

        // No tokens were minted.
        assertEq(token.totalSupply(), 0);
        assertEq(token.balanceOf(alice), 0);
    }

    function testFuzzDifferentDepositsDoNotDoubleCount(uint96 a, uint96 b) public {
        vm.assume(a > 0 && b > 0);

        vm.startPrank(minter);

        token.mintOnce(DEPOSIT_A, alice, uint256(a));
        token.mintOnce(DEPOSIT_B, bob, uint256(b));

        vm.stopPrank();

        assertEq(token.totalSupply(), uint256(a) + uint256(b));
    }
}
