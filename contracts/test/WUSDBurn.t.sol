// SPDX-License-Identifier: MIT
pragma solidity ^0.8.24;

import {Test} from "forge-std/Test.sol";
import {WUSD} from "../src/WUSD.sol";

contract WUSDBurnTest is Test {
    WUSD internal token;

    address internal admin = makeAddr("admin");
    address internal minter = makeAddr("minter");
    address internal alice = makeAddr("alice");
    address internal bob = makeAddr("bob");

    bytes32 internal constant DEPOSIT_ID = keccak256(bytes("DEP-BURN-1001"));

    bytes32 internal constant BURN_ID = keccak256(bytes("BURN-1001"));

    bytes32 internal constant PAYOUT_REF = keccak256(bytes("PAYOUT-1001"));

    uint256 internal constant AMOUNT = 250_500_000;

    event BurnRequested(
        bytes32 indexed burnId, address indexed account, bytes32 indexed payoutReference, uint256 amount
    );

    function setUp() public {
        token = new WUSD(admin, minter);

        vm.prank(minter);

        token.mintOnce(DEPOSIT_ID, alice, AMOUNT);
    }

    function testBurnReducesBalanceAndSupply() public {
        vm.prank(alice);

        token.requestBurn(BURN_ID, PAYOUT_REF, 100_000_000);

        assertEq(token.balanceOf(alice), 150_500_000);

        assertEq(token.totalSupply(), 150_500_000);
    }

    function testBurnStoresExactRecord() public {
        vm.prank(alice);

        token.requestBurn(BURN_ID, PAYOUT_REF, AMOUNT);

        (address account, bytes32 payoutReference, uint256 amount, bool processed) = token.burnRecord(BURN_ID);

        assertEq(account, alice);
        assertEq(payoutReference, PAYOUT_REF);
        assertEq(amount, AMOUNT);
        assertTrue(processed);
    }

    function testEmitsBurnRequested() public {
        vm.expectEmit(true, true, true, true);

        emit BurnRequested(BURN_ID, alice, PAYOUT_REF, AMOUNT);

        vm.prank(alice);

        token.requestBurn(BURN_ID, PAYOUT_REF, AMOUNT);
    }

    function testDuplicateBurnIdReverts() public {
        vm.startPrank(alice);

        token.requestBurn(BURN_ID, PAYOUT_REF, 100_000_000);

        vm.expectRevert(abi.encodeWithSelector(WUSD.BurnAlreadyRequested.selector, BURN_ID));

        token.requestBurn(BURN_ID, PAYOUT_REF, 100_000_000);

        vm.stopPrank();

        assertEq(token.totalSupply(), 150_500_000);
    }

    function testAnotherWalletCannotBurnAlicesTokens() public {
        vm.prank(bob);
        vm.expectRevert();

        token.requestBurn(BURN_ID, PAYOUT_REF, AMOUNT);

        assertEq(token.balanceOf(alice), AMOUNT);
    }

    function testZeroBurnIdReverts() public {
        vm.expectRevert(WUSD.InvalidBurnId.selector);

        vm.prank(alice);

        token.requestBurn(bytes32(0), PAYOUT_REF, AMOUNT);
    }

    function testZeroPayoutReferenceReverts() public {
        vm.expectRevert(WUSD.InvalidPayoutReference.selector);

        vm.prank(alice);

        token.requestBurn(BURN_ID, bytes32(0), AMOUNT);
    }

    function testZeroAmountReverts() public {
        vm.expectRevert(WUSD.InvalidAmount.selector);

        vm.prank(alice);

        token.requestBurn(BURN_ID, PAYOUT_REF, 0);
    }

    function testFuzzBurnCannotIncreaseSupply(uint96 requested) public {
        vm.assume(requested > 0);
        vm.assume(requested <= AMOUNT);

        uint256 oldSupply = token.totalSupply();

        vm.prank(alice);

        token.requestBurn(BURN_ID, PAYOUT_REF, requested);

        assertEq(token.totalSupply(), oldSupply - requested);
    }
}
