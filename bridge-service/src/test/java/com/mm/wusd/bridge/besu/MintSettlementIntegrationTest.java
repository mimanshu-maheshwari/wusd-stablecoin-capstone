package com.mm.wusd.bridge.besu;

import com.mm.wusd.bridge.outbox.MintOutboxRepository;
import com.mm.wusd.bridge.outbox.MintWorkClaim;
import com.mm.wusd.bridge.settlement.FencedMintFinalizer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.math.BigInteger;
import java.time.Duration;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(
  properties = {
    "spring.kafka.listener.auto-startup=false",
    "spring.kafka.listener.ack-mode=manual_immediate",
    "spring.kafka.admin.auto-create=false",
    "wusd.outbox.worker.enabled=false"
  }
)
class MintSettlementIntegrationTest {

  static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
    "postgres:17").withDatabaseName("wusd_mint_it").withUsername(
    "test").withPassword("test");

  static {
    POSTGRES.start();
  }

  private static final String CONTRACT =
    "0x2222222222222222222222222222222222222222";

  private static final String RECIPIENT =
    "0x1111111111111111111111111111111111111111";

  private static final String SIGNER =
    "0x3333333333333333333333333333333333333333";

  private static final String TX = "0x" + "a".repeat(64);

  private static final String BLOCK = "0x" + "b".repeat(64);

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {

    registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);

    registry.add("spring.datasource.username", POSTGRES::getUsername);

    registry.add("spring.datasource.password", POSTGRES::getPassword);
  }

  @Autowired
  FencedMintFinalizer finalizer;

  @Autowired
  JdbcTemplate jdbc;

  @Autowired
  MintOutboxRepository outbox;

  @Autowired
  MintSettlementRepository settlement;

  @BeforeEach
  void clean() {

    jdbc.update("DELETE FROM core_banking_settlement_notice");
    jdbc.update("DELETE FROM mint_verification");
    jdbc.update("DELETE FROM signed_transaction_attempt");
    jdbc.update("DELETE FROM signer_nonce_reservation");
    jdbc.update("DELETE FROM signer_nonce_cursor");
    jdbc.update("DELETE FROM mint_intent");
    jdbc.update("DELETE FROM mint_outbox");
    jdbc.update("DELETE FROM kafka_inbox");
    jdbc.update("DELETE FROM mint_operations");
  }

  private Fixture setupFixture() {

    String depositId = "DEP-" + UUID.randomUUID();

    jdbc.update(
      """
        INSERT INTO mint_operations (
            deposit_id, user_id, wallet_address, amount_units,
            currency, status, payload_hash
        ) VALUES (?, 'test-user', ?, 250500000, 'USD', 'MINTING', ?)
        """, depositId, RECIPIENT, "0".repeat(64)
    );

    String key = WusdAbi.depositKey(depositId);

    assertTrue(outbox.enqueue(depositId));

    MintWorkClaim claim = outbox.claimBatch(
      "pod-A", 1,
      Duration.ofSeconds(120)
    ).getFirst();

    jdbc.update(
      """
        INSERT INTO mint_intent (
            outbox_id, deposit_id,
            chain_id, contract_address,
            deposit_key, recipient, amount_units
        )
        VALUES (?, ?, 1337, ?, ?, ?, 250500000)
        """, claim.id(), depositId, CONTRACT, key, RECIPIENT
    );

    jdbc.update(
      """
        INSERT INTO signer_nonce_cursor (
            chain_id, signer_address, next_nonce
        ) VALUES (1337, ?, 43)
        """, SIGNER
    );

    Long reservationId = jdbc.queryForObject(
      """
        INSERT INTO signer_nonce_reservation (
            chain_id, signer_address,
            account_nonce, outbox_id, status
        )
        VALUES (1337, ?, 42, ?, 'SIGNED')
        RETURNING id
        """, Long.class, SIGNER, claim.id()
    );

    jdbc.update(
      """
        INSERT INTO signed_transaction_attempt (
            reservation_id, attempt_number,
            transaction_hash, signed_raw_tx,
            recipient, value_wei,
            gas_limit, gas_price_wei, calldata
        )
        VALUES (?, 1, ?, '0xdeadbeef',
                ?, 0, 200000, 1000000000, ?)
        """, reservationId, TX, CONTRACT,
      WusdAbi.encodeMint(key, RECIPIENT, BigInteger.valueOf(250_500_000))
    );

    return new Fixture(claim, key);
  }

  private VerifiedMint evidence(Fixture fixture) {

    return new VerifiedMint(
      fixture.claim().id(), 1337L, TX, BLOCK, 25L, 1L, CONTRACT,
      fixture.depositKey(), RECIPIENT, BigInteger.valueOf(250_500_000)
    );
  }

  private long verificationCount() {
    return jdbc.queryForObject(
      "SELECT COUNT(*) FROM mint_verification", Long.class);
  }

  @Test
  void verifiedEvidenceCommitsExactlyOnce() {

    Fixture fixture = setupFixture();

    assertTrue(settlement.recordVerified(fixture.claim(), evidence(fixture)));

    assertEquals(1L, verificationCount());

    assertEquals(
      "VERIFIED", jdbc.queryForObject(
        "SELECT status FROM mint_outbox WHERE id = ?", String.class,
        fixture.claim().id()
      )
    );
  }

  @Test
  void wrongAmountCannotBePersisted() {

    Fixture fixture = setupFixture();

    VerifiedMint valid = evidence(fixture);

    VerifiedMint wrong = new VerifiedMint(
      valid.outboxId(), valid.chainId(), valid.transactionHash(),
      valid.blockHash(), valid.blockNumber(), valid.logIndex(),
      valid.contract(), valid.depositKey(), valid.recipient(),
      BigInteger.valueOf(999_000_000)
    );

    assertThrows(
      IllegalStateException.class,
      () -> settlement.recordVerified(fixture.claim(), wrong)
    );

    assertEquals(0L, verificationCount());
  }

  @Test
  void expiredLeaseCannotPersistEvidence() {

    Fixture fixture = setupFixture();

    jdbc.update(
      """
        UPDATE mint_outbox
        SET lease_expires_at =
            now() - INTERVAL '1 second'
        WHERE id = ?
        """, fixture.claim().id()
    );

    assertFalse(settlement.recordVerified(fixture.claim(), evidence(fixture)));
    assertEquals(0L, verificationCount());
  }

  @Test
  void verifiedMintFinalizesDepositAndCreatesNoticeAtomically() {

    Fixture fixture = setupFixture();
    var claim = fixture.claim();

    assertTrue(
      finalizer.finalizeMint(
        claim,
        evidence(fixture)
      )
    );

    String depositId = jdbc.queryForObject(
      """
        SELECT deposit_id
        FROM mint_outbox
        WHERE id = ?
        """,
      String.class,
      claim.id()
    );

    String businessStatus = jdbc.queryForObject(
      """
        SELECT status
        FROM mint_operations
        WHERE deposit_id = ?
        """,
      String.class,
      depositId
    );

    assertEquals("MINTED", businessStatus);

    assertEquals(
      "VERIFIED",
      jdbc.queryForObject(
        """
          SELECT status
          FROM mint_outbox
          WHERE id = ?
          """,
        String.class,
        claim.id()
      )
    );

    Long noticeCount = jdbc.queryForObject(
      """
        SELECT COUNT(*)
        FROM core_banking_settlement_notice
        WHERE deposit_id = ?
          AND status = 'READY'
        """,
      Long.class,
      depositId
    );

    assertEquals(1L, noticeCount);
    assertEquals(1L, verificationCount());
  }

  @Test
  void staleWorkerCannotFinalizeMint() {

    Fixture fixture = setupFixture();
    var claim = fixture.claim();

    jdbc.update(
      """
        UPDATE mint_outbox
        SET lease_expires_at =
            now() - INTERVAL '1 second'
        WHERE id = ?
        """,
      claim.id()
    );

    assertFalse(
      finalizer.finalizeMint(
        claim,
        evidence(fixture)
      )
    );

    assertEquals(0L, verificationCount());

    Long notices = jdbc.queryForObject(
      """
        SELECT COUNT(*)
        FROM core_banking_settlement_notice
        """,
      Long.class
    );

    assertEquals(0L, notices);
  }

  @Test
  void noticeInsertFailureRollsBackEntireMintFinalization() {

    Fixture fixture = setupFixture();

    jdbc.execute(
      """
        ALTER TABLE core_banking_settlement_notice
        ADD CONSTRAINT chk_test_reject_notice
        CHECK (false)
        """
    );

    try {
      assertThrows(
        org.springframework.dao.DataIntegrityViolationException.class,
        () -> finalizer.finalizeMint(
          fixture.claim(),
          evidence(fixture)
        )
      );

      assertEquals(0L, verificationCount());

      assertNotEquals(
        "MINTED",
        jdbc.queryForObject(
          """
            SELECT m.status
            FROM mint_operations m
            JOIN mint_outbox o
              ON o.deposit_id = m.deposit_id
            WHERE o.id = ?
            """,
          String.class,
          fixture.claim().id()
        )
      );

      assertEquals(
        "CLAIMED",
        jdbc.queryForObject(
          """
            SELECT status
            FROM mint_outbox
            WHERE id = ?
            """,
          String.class,
          fixture.claim().id()
        )
      );

    } finally {
      jdbc.execute(
        """
          ALTER TABLE core_banking_settlement_notice
          DROP CONSTRAINT chk_test_reject_notice
          """
      );
    }
  }

  private record Fixture(
    MintWorkClaim claim, String depositKey
  ) {}
}