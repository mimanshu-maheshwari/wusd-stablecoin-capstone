package com.mm.wusd.bank;

import static com.mm.wusd.bank.BankModel.*;
import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(
        webEnvironment =
                SpringBootTest.WebEnvironment.RANDOM_PORT,

        properties = {
                "bank.outbox.enabled=false",
                "bank.snapshot.page-size=2"
        }
)
class BankIntegrationTest {

    private static final String AUDIT_TOKEN =
            "test-audit-token-01234567890123456789";

    private static final String OPERATION_TOKEN =
            "test-operation-token-01234567890123456789";

    private static final String WALLET =
            "0x1111111111111111111111111111111111111111";

    private static final String CONTRACT =
            "0x2222222222222222222222222222222222222222";

    private static final String BURN_ID =
            "0x" + "33".repeat(32);

    private static final String REFERENCE =
            "0x" + "44".repeat(32);

    private static final long CHAIN_ID = 1337L;

    @Container
    static final GenericContainer<?> POSTGRES =
            new GenericContainer<>(
                    "postgres:17-alpine"
            )
                    .withEnv(
                            "POSTGRES_DB",
                            "bank"
                    )
                    .withEnv(
                            "POSTGRES_USER",
                            "bank"
                    )
                    .withEnv(
                            "POSTGRES_PASSWORD",
                            "test-password"
                    )
                    .withExposedPorts(5432)
                    .waitingFor(
                            Wait.forLogMessage(
                                    ".*database system is ready to accept connections.*\\s",
                                    2
                            )
                    );

    @DynamicPropertySource
    static void properties(
            DynamicPropertyRegistry registry
    ) {

        registry.add(
                "spring.datasource.url",
                () -> "jdbc:postgresql://"
                        + POSTGRES.getHost()
                        + ":"
                        + POSTGRES.getMappedPort(5432)
                        + "/bank"
        );

        registry.add(
                "spring.datasource.username",
                () -> "bank"
        );

        registry.add(
                "spring.datasource.password",
                () -> "test-password"
        );

        registry.add(
                "bank.security.audit-token",
                () -> AUDIT_TOKEN
        );

        registry.add(
                "bank.security.operation-token",
                () -> OPERATION_TOKEN
        );

        registry.add(
                "bank.deployment.chain-id",
                () -> CHAIN_ID
        );

        registry.add(
                "bank.deployment.contract-address",
                () -> CONTRACT
        );
    }

    @Autowired
    BankLedgerService ledger;

    @Autowired
    BankSnapshotService snapshots;

    @Autowired
    JdbcTemplate jdbc;

    @LocalServerPort
    int port;

    RestClient http;

    @BeforeEach
    void resetDatabase() {

        jdbc.execute(
                """
                TRUNCATE TABLE
                    bank_audit_snapshot_entry,
                    bank_audit_snapshot,
                    bank_deposit_outbox,
                    bank_journal,
                    bank_ledger_entry,
                    bank_payout_authorization
                RESTART IDENTITY
                """
        );

        jdbc.update(
                """
                UPDATE bank_backing_balance
                SET amount_units = 0
                WHERE singleton_id = 1
                """
        );

        jdbc.update(
                """
                UPDATE bank_ledger_clock
                SET closed_through =
                    '1970-01-01T00:00:00Z'
                WHERE singleton_id = 1
                """
        );

        http = RestClient.builder()
                .baseUrl(
                        "http://localhost:" + port
                )
                .build();
    }

    @Test
    void depositCreatesLedgerJournalAndOutbox() {

        DepositResponse response =
                ledger.deposit(deposit("DEP-1"));

        assertEquals(
                "POSTED",
                response.status()
        );

        assertEquals(
                "250500000",
                response.amountUnits()
        );

        assertEquals(
                1L,
                count("bank_ledger_entry")
        );

        assertEquals(
                1L,
                count("bank_journal")
        );

        assertEquals(
                1L,
                count("bank_deposit_outbox")
        );

        assertEquals(
                new BigInteger("250500000"),
                backing()
        );
    }

    @Test
    void repeatedDepositReturnsOriginalReceipt() {

        DepositResponse first =
                ledger.deposit(deposit("DEP-1"));

        DepositResponse second =
                ledger.deposit(deposit("DEP-1"));

        assertEquals(
                first.bankReceiptId(),
                second.bankReceiptId()
        );

        assertEquals(
                1L,
                count("bank_ledger_entry")
        );

        assertEquals(
                new BigInteger("250500000"),
                backing()
        );
    }

    @Test
    void conflictingDepositIsRejected() {

        ledger.deposit(deposit("DEP-1"));

        ResponseStatusException exception =
                assertThrows(
                        ResponseStatusException.class,
                        () -> ledger.deposit(
                                new DepositRequest(
                                        "DEP-1",
                                        "USER-42",
                                        WALLET,
                                        new BigDecimal("300"),
                                        "USD"
                                )
                        )
                );

        assertEquals(
                409,
                exception.getStatusCode().value()
        );

        assertEquals(
                new BigInteger("250500000"),
                backing()
        );

        assertEquals(
                1L,
                count("bank_ledger_entry")
        );
    }

    @Test
    void concurrentDepositRetriesPostExactlyOnce()
            throws Exception {

        try (var executor =
                     Executors.newFixedThreadPool(10)) {

            var tasks =
                    new ArrayList<
                            java.util.concurrent.Future<
                                    DepositResponse>>();

            for (int i = 0; i < 30; i++) {

                tasks.add(
                        executor.submit(
                                () -> ledger.deposit(
                                        deposit("DEP-1")
                                )
                        )
                );
            }

            var expected = tasks.getFirst()
                    .get(20, TimeUnit.SECONDS)
                    .bankReceiptId();

            for (var task : tasks) {

                assertEquals(
                        expected,
                        task.get(
                                20,
                                TimeUnit.SECONDS
                        ).bankReceiptId()
                );
            }
        }

        assertEquals(
                1L,
                count("bank_ledger_entry")
        );

        assertEquals(
                1L,
                count("bank_journal")
        );

        assertEquals(
                1L,
                count("bank_deposit_outbox")
        );
    }

    @Test
    void unauthorizedPayoutDoesNotReduceBacking() {

        ledger.deposit(deposit("DEP-1"));

        ResponseStatusException exception =
                assertThrows(
                        ResponseStatusException.class,
                        () -> ledger.payout(
                                payoutId(),
                                payoutId(),
                                payout()
                        )
                );

        assertEquals(
                403,
                exception.getStatusCode().value()
        );

        assertEquals(
                new BigInteger("250500000"),
                backing()
        );
    }

    @Test
    void concurrentPayoutRetriesPayExactlyOnce()
            throws Exception {

        ledger.deposit(deposit("DEP-1"));

        authorize();

        try (var executor =
                     Executors.newFixedThreadPool(3)) {

            var tasks =
                    new ArrayList<
                            java.util.concurrent.Future<
                                    PayoutResponse>>();

            for (int i = 0; i < 3; i++) {

                tasks.add(
                        executor.submit(
                                () -> ledger.payout(
                                        payoutId(),
                                        payoutId(),
                                        payout()
                                )
                        )
                );
            }

            var expected = tasks.getFirst()
                    .get(20, TimeUnit.SECONDS)
                    .bankReceiptId();

            for (var task : tasks) {

                assertEquals(
                        expected,
                        task.get(
                                20,
                                TimeUnit.SECONDS
                        ).bankReceiptId()
                );
            }
        }

        assertEquals(
                2L,
                count("bank_ledger_entry")
        );

        assertEquals(
                2L,
                count("bank_journal")
        );

        assertEquals(
                new BigInteger("150500000"),
                backing()
        );
    }

    @Test
    void insufficientBackingRejectsPayout() {

        authorize();

        ResponseStatusException exception =
                assertThrows(
                        ResponseStatusException.class,
                        () -> ledger.payout(
                                payoutId(),
                                payoutId(),
                                payout()
                        )
                );

        assertEquals(
                409,
                exception.getStatusCode().value()
        );

        assertEquals(
                BigInteger.ZERO,
                backing()
        );

        assertEquals(
                0L,
                count("bank_ledger_entry")
        );
    }

    @Test
    void auditTokenCannotPostDeposit() {

        RestClientResponseException exception =
                assertThrows(
                        RestClientResponseException.class,

                        () -> http.post()
                                .uri(
                                        "/api/v1/fiat-deposits"
                                )
                                .headers(
                                        h -> h.setBearerAuth(
                                                AUDIT_TOKEN
                                        )
                                )
                                .body(deposit("DEP-1"))
                                .retrieve()
                                .toBodilessEntity()
                );

        assertEquals(
                401,
                exception.getStatusCode().value()
        );

        assertEquals(
                0L,
                count("bank_ledger_entry")
        );
    }

    @Test
    void operationTokenCannotReadAuditSnapshot() {

        Instant cutoff = bankNow();

        RestClientResponseException exception =
                assertThrows(
                        RestClientResponseException.class,

                        () -> http.get()
                                .uri(
                                        builder -> builder
                                                .path(
                                                        "/internal/v1/audit/ledger-snapshot"
                                                )
                                                .queryParam(
                                                        "asOf",
                                                        cutoff.toString()
                                                )
                                                .build()
                                )
                                .headers(
                                        h -> h.setBearerAuth(
                                                OPERATION_TOKEN
                                        )
                                )
                                .retrieve()
                                .toBodilessEntity()
                );

        assertEquals(
                401,
                exception.getStatusCode().value()
        );
    }

    @Test
    void authorizedHttpAuditReturnsLedgerEvidence() {

        ledger.deposit(deposit("DEP-1"));

        Instant cutoff = bankNow();

        SnapshotPage page =
                http.get()
                        .uri(
                                builder -> builder
                                        .path(
                                                "/internal/v1/audit/ledger-snapshot"
                                        )
                                        .queryParam(
                                                "asOf",
                                                cutoff.toString()
                                        )
                                        .build()
                        )
                        .headers(
                                h -> h.setBearerAuth(
                                        AUDIT_TOKEN
                                )
                        )
                        .retrieve()
                        .body(SnapshotPage.class);

        assertNotNull(page);

        assertEquals(
                cutoff,
                page.closedThrough()
        );

        assertEquals(
                1L,
                page.totalEntries()
        );

        assertEquals(
                "250500000",
                page.entries()
                        .getFirst()
                        .amountUnits()
        );

        assertEquals(
                "MINT_BACKING_CREDIT",
                page.entries()
                        .getFirst()
                        .postingKind()
        );
    }

    @Test
    void paginationRemainsStableAfterNewDeposit() {

        ledger.deposit(deposit("DEP-1"));
        ledger.deposit(deposit("DEP-2"));
        ledger.deposit(deposit("DEP-3"));

        Instant cutoff = bankNow();

        SnapshotPage first =
                snapshots.snapshot(cutoff, null);

        assertEquals(
                3L,
                first.totalEntries()
        );

        assertEquals(
                2,
                first.entries().size()
        );

        assertNotNull(
                first.nextCursor()
        );

        ledger.deposit(deposit("DEP-4"));

        SnapshotPage second =
                snapshots.snapshot(
                        cutoff,
                        first.nextCursor()
                );

        assertEquals(
                first.snapshotId(),
                second.snapshotId()
        );

        assertEquals(
                first.closedThrough(),
                second.closedThrough()
        );

        assertEquals(
                3L,
                second.totalEntries()
        );

        assertEquals(
                1,
                second.entries().size()
        );

        assertNull(
                second.nextCursor()
        );

        SnapshotPage latest =
                snapshots.snapshot(
                        bankNow(),
                        null
                );

        assertEquals(
                4L,
                latest.totalEntries()
        );
    }

    @Test
    void newPostingCannotEnterClosedAuditPeriod() {

        ledger.deposit(deposit("DEP-1"));

        Instant cutoff = bankNow();

        snapshots.snapshot(cutoff, null);

        ledger.deposit(deposit("DEP-2"));

        Instant postedAt =
                jdbc.queryForObject(
                        """
                        SELECT posted_at
                        FROM bank_ledger_entry
                        WHERE operation_id =
                            'deposit:DEP-2'
                        """,
                        (rs, row) ->
                                rs.getObject(
                                        1,
                                        OffsetDateTime.class
                                ).toInstant()
                );

        assertNotNull(postedAt);

        assertTrue(
                postedAt.isAfter(cutoff)
        );

        SnapshotPage repeated =
                snapshots.snapshot(
                        cutoff,
                        null
                );

        assertEquals(
                1L,
                repeated.totalEntries()
        );
    }

    @Test
    void futureCutoffIsRejected() {

        ResponseStatusException exception =
                assertThrows(
                        ResponseStatusException.class,
                        () -> snapshots.snapshot(
                                bankNow().plusSeconds(3600),
                                null
                        )
                );

        assertEquals(
                400,
                exception.getStatusCode().value()
        );
    }

    @Test
    void immutableLedgerCannotBeModified() {

        ledger.deposit(deposit("DEP-1"));

        DataAccessException exception =
                assertThrows(
                        DataAccessException.class,
                        () -> jdbc.update(
                                """
                                UPDATE bank_ledger_entry
                                SET amount_units = 1
                                """
                        )
                );

        SQLException sqlException =
                assertInstanceOf(
                        SQLException.class,
                        exception.getMostSpecificCause()
                );

        assertEquals(
                "P0001",
                sqlException.getSQLState()
        );

        assertTrue(
                sqlException.getMessage()
                        .contains(
                                "Bank ledger evidence is immutable"
                        )
        );
    }

    @Test
    void journalFailureRollsBackDeposit() {

        jdbc.execute(
                """
                CREATE OR REPLACE FUNCTION
                    inject_journal_failure()
                RETURNS TRIGGER
                LANGUAGE plpgsql
                AS $$
                BEGIN
                    RAISE EXCEPTION
                        'injected journal failure';
                END;
                $$
                """
        );

        jdbc.execute(
                """
                CREATE TRIGGER inject_journal_failure_trigger
                BEFORE INSERT ON bank_journal
                FOR EACH ROW
                EXECUTE FUNCTION inject_journal_failure()
                """
        );

        try {

            DataAccessException exception =
                    assertThrows(
                            DataAccessException.class,
                            () -> ledger.deposit(
                                    deposit("DEP-1")
                            )
                    );

            SQLException cause = assertInstanceOf(
                    SQLException.class,
                    exception.getMostSpecificCause()
            );

            assertEquals(
                    "P0001",
                    cause.getSQLState()
            );

            assertTrue(
                    cause.getMessage()
                            .contains(
                                    "injected journal failure"
                            )
            );

            assertEquals(
                    0L,
                    count("bank_ledger_entry")
            );

            assertEquals(
                    0L,
                    count("bank_journal")
            );

            assertEquals(
                    0L,
                    count("bank_deposit_outbox")
            );

            assertEquals(
                    BigInteger.ZERO,
                    backing()
            );

        } finally {

            jdbc.execute(
                    """
                    DROP TRIGGER
                        inject_journal_failure_trigger
                    ON bank_journal
                    """
            );

            jdbc.execute(
                    """
                    DROP FUNCTION
                        inject_journal_failure()
                    """
            );
        }
    }

    @Test
    void outboxFailureRollsBackEntireDeposit() {

        jdbc.execute(
                """
                CREATE OR REPLACE FUNCTION
                    inject_outbox_failure()
                RETURNS TRIGGER
                LANGUAGE plpgsql
                AS $$
                BEGIN
                    RAISE EXCEPTION
                        'injected outbox failure';
                END;
                $$
                """
        );

        jdbc.execute(
                """
                CREATE TRIGGER inject_outbox_failure_trigger
                BEFORE INSERT ON bank_deposit_outbox
                FOR EACH ROW
                EXECUTE FUNCTION inject_outbox_failure()
                """
        );

        try {

            DataAccessException exception =
                    assertThrows(
                            DataAccessException.class,
                            () -> ledger.deposit(
                                    deposit("DEP-1")
                            )
                    );

            SQLException cause = assertInstanceOf(
                    SQLException.class,
                    exception.getMostSpecificCause()
            );

            assertEquals(
                    "P0001",
                    cause.getSQLState()
            );

            assertTrue(
                    cause.getMessage()
                            .contains(
                                    "injected outbox failure"
                            )
            );

            assertEquals(
                    0L,
                    count("bank_ledger_entry")
            );

            assertEquals(
                    0L,
                    count("bank_journal")
            );

            assertEquals(
                    0L,
                    count("bank_deposit_outbox")
            );

            assertEquals(
                    BigInteger.ZERO,
                    backing()
            );

        } finally {

            jdbc.execute(
                    """
                    DROP TRIGGER
                        inject_outbox_failure_trigger
                    ON bank_deposit_outbox
                    """
            );

            jdbc.execute(
                    """
                    DROP FUNCTION
                        inject_outbox_failure()
                    """
            );
        }
    }

    @Test
    void discardedPayoutResponseCanBeRecoveredByRetry() {

        ledger.deposit(deposit("DEP-1"));

        authorize();

        // Deliberately discard the first response.
        // The bank transaction still commits.

        http.put()
                .uri(
                        "/api/v1/fiat-payouts/{payoutId}",
                        payoutId()
                )
                .headers(
                        h -> h.setBearerAuth(
                                OPERATION_TOKEN
                        )
                )
                .header(
                        "Idempotency-Key",
                        payoutId()
                )
                .body(payout())
                .retrieve()
                .toBodilessEntity();

        PayoutResponse recovered =
                http.put()
                        .uri(
                                "/api/v1/fiat-payouts/{payoutId}",
                                payoutId()
                        )
                        .headers(
                                h -> h.setBearerAuth(
                                        OPERATION_TOKEN
                                )
                        )
                        .header(
                                "Idempotency-Key",
                                payoutId()
                        )
                        .body(payout())
                        .retrieve()
                        .body(PayoutResponse.class);

        assertNotNull(recovered);

        assertEquals(
                "SETTLED",
                recovered.status()
        );

        assertEquals(
                2L,
                count("bank_ledger_entry")
        );

        assertEquals(
                new BigInteger("150500000"),
                backing()
        );

        String receipt = jdbc.queryForObject(
                """
                SELECT ledger_entry_id::text
                FROM bank_ledger_entry
                WHERE flow = 'BURN'
                """,
                String.class
        );

        assertEquals(
                receipt,
                recovered.bankReceiptId().toString()
        );
    }

    private DepositRequest deposit(String id) {

        return new DepositRequest(
                id,
                "USER-42",
                WALLET,
                new BigDecimal("250.50"),
                "USD"
        );
    }

    private PayoutRequest payout() {

        return new PayoutRequest(
                BURN_ID,
                REFERENCE,
                WALLET,
                new BigInteger("100000000")
        );
    }

    private void authorize() {

        ledger.authorizePayout(
                new PayoutAuthorizationRequest(
                        BURN_ID,
                        REFERENCE,
                        WALLET,
                        new BigInteger("100000000")
                )
        );
    }

    private String payoutId() {

        return "wusd-burn:"
                + CHAIN_ID
                + ":"
                + CONTRACT
                + ":"
                + BURN_ID;
    }

    private BigInteger backing() {

        BigDecimal amount = jdbc.queryForObject(
                """
                SELECT amount_units
                FROM bank_backing_balance
                WHERE singleton_id = 1
                """,
                BigDecimal.class
        );

        assertNotNull(amount);

        return amount.toBigIntegerExact();
    }

    private Instant bankNow() {

        return jdbc.queryForObject(
                "SELECT clock_timestamp()",
                (rs, row) ->
                        rs.getObject(
                                1,
                                OffsetDateTime.class
                        ).toInstant()
        );
    }

    private long count(String table) {

        Long count = jdbc.queryForObject(
                "SELECT count(*) FROM " + table,
                Long.class
        );

        assertNotNull(count);

        return count;
    }
}
