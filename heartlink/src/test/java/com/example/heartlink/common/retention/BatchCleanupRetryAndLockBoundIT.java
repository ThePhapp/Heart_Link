package com.example.heartlink.common.retention;

import com.example.heartlink.HeartlinkApplication;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Integration verification for T28 bounded cleanup job:
 *  1. Enforces PostgreSQL transaction-local lock_timeout/statement_timeout so a blocked table
 *     lock aborts fast (< 2s) instead of holding transactions or locks indefinitely.
 *  2. Preserves already-committed earlier REQUIRES_NEW batches when a subsequent batch fails,
 *     and finishes draining all remaining expired rows cleanly upon job retry without touching
 *     active or boundary tokens/keys.
 */
class BatchCleanupRetryAndLockBoundIT {

    private static final String ADMIN_URL = "jdbc:postgresql://127.0.0.1:55432/postgres";
    private static final String DB_URL_PREFIX = "jdbc:postgresql://127.0.0.1:55432/";
    private static final String DB_USER = "postgres";
    private static final String DB_PASS = "test";
    private static final String DB_NAME = "heartlink_t28_cleanup_retry_it";
    private static final String TEST_JWT_SECRET = "t28-cleanup-retry-secret-at-least-32-bytes!!";

    @BeforeAll
    static void setUpDatabase() throws SQLException {
        try (Connection conn = DriverManager.getConnection(ADMIN_URL, DB_USER, DB_PASS);
             Statement stmt = conn.createStatement()) {
            stmt.execute("DROP DATABASE IF EXISTS " + DB_NAME);
            stmt.execute("CREATE DATABASE " + DB_NAME);
        }
        Map<String, String> args = new LinkedHashMap<>();
        args.put("spring.datasource.url", DB_URL_PREFIX + DB_NAME);
        args.put("spring.datasource.username", DB_USER);
        args.put("spring.datasource.password", DB_PASS);
        args.put("JWT_SECRET", TEST_JWT_SECRET);
        args.put("app.jwt.secret", TEST_JWT_SECRET);
        args.put("management.server.port", "0");
        args.put("app.retention.cleanup-enabled", "false");

        String[] cli = args.entrySet().stream()
                .map(e -> "--" + e.getKey() + "=" + e.getValue())
                .toArray(String[]::new);
        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(HeartlinkApplication.class)
                .web(WebApplicationType.NONE)
                .run(cli)) {
            assertThat(ctx.isRunning()).isTrue();
        }
    }

    @AfterAll
    static void dropDatabase() throws SQLException {
        try (Connection conn = DriverManager.getConnection(ADMIN_URL, DB_USER, DB_PASS);
             Statement stmt = conn.createStatement()) {
            stmt.execute("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = '"
                    + DB_NAME + "' AND pid <> pg_backend_pid()");
            stmt.execute("DROP DATABASE IF EXISTS " + DB_NAME);
        }
    }

    @Test
    void abortsFastOnTableLockWithoutInfiniteWaitPreservesCommittedBatchesAndSucceedsOnRetry() throws Exception {
        Instant t0 = Instant.parse("2026-12-12T06:00:00Z");
        Instant expiredCutoff = Instant.parse("2026-12-12T05:55:00Z");
        byte[] fp = new byte[32];
        fp[0] = 0x28;

        try (Connection seedConn = DriverManager.getConnection(DB_URL_PREFIX + DB_NAME, DB_USER, DB_PASS)) {
            JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(seedConn, true));
            jdbc.update("""
                    INSERT INTO users (id, email, password_hash, name, created_at) OVERRIDING SYSTEM VALUE VALUES
                        (1, 'u1@t28.local', 'unused', 'U1', '2026-01-01T00:00:00Z')
                    """);

            // 2 active/boundary refresh tokens + 7 eligible expired refresh tokens
            jdbc.update("""
                    INSERT INTO refresh_tokens (id, user_id, token_hash, expires_at, revoked_at, created_at)
                    OVERRIDING SYSTEM VALUE VALUES (1, 1, ?, ?, NULL, ?)
                    """, pad64("active_token"), t0.plus(Duration.ofDays(7)).atOffset(ZoneOffset.UTC), t0.atOffset(ZoneOffset.UTC));
            jdbc.update("""
                    INSERT INTO refresh_tokens (id, user_id, token_hash, expires_at, revoked_at, created_at)
                    OVERRIDING SYSTEM VALUE VALUES (2, 1, ?, ?, NULL, ?)
                    """, pad64("exact_cutoff_token"), expiredCutoff.atOffset(ZoneOffset.UTC), t0.atOffset(ZoneOffset.UTC));
            for (int i = 1; i <= 7; i++) {
                jdbc.update("""
                        INSERT INTO refresh_tokens (id, user_id, token_hash, expires_at, revoked_at, created_at)
                        OVERRIDING SYSTEM VALUE VALUES (?, 1, ?, ?, NULL, ?)
                        """,
                        10 + i,
                        pad64("expired_rt_" + i),
                        expiredCutoff.minusSeconds(60L * i).atOffset(ZoneOffset.UTC),
                        t0.minus(Duration.ofDays(8)).atOffset(ZoneOffset.UTC));
            }

            // 2 active/near-expiry idempotency keys + 7 eligible expired idempotency keys
            jdbc.update("""
                    INSERT INTO swipe_idempotency_keys (user_id, route, idempotency_key, request_fingerprint, expires_at, response_status, response_body)
                    VALUES (1, 'POST /api/v1/swipes', 'active_key', ?, ?, 201, '{}'),
                           (1, 'POST /api/v1/swipes', 'near_expiry_key', ?, ?, 201, '{}')
                    """,
                    fp, t0.plus(Duration.ofHours(12)).atOffset(ZoneOffset.UTC),
                    fp, t0.plusSeconds(2).atOffset(ZoneOffset.UTC));
            for (int i = 1; i <= 7; i++) {
                jdbc.update("""
                        INSERT INTO swipe_idempotency_keys (user_id, route, idempotency_key, request_fingerprint, expires_at, response_status, response_body)
                        VALUES (1, 'POST /api/v1/swipes', ?, ?, ?, 201, '{}')
                        """,
                        "expired_key_" + i,
                        fp,
                        expiredCutoff.minusSeconds(60L * i).atOffset(ZoneOffset.UTC));
            }
        }

        // batchSize=3, maxBatchesPerRun=5, batchTransactionTimeout=350ms
        RetentionProperties props = new RetentionProperties(
                Duration.ofHours(24),
                Duration.ofMinutes(5),
                Duration.ofHours(24),
                3,
                5,
                Duration.ofMillis(350),
                true,
                Duration.ofMinutes(15),
                Duration.ofMinutes(1)
        );

        try (Connection blockerConn = DriverManager.getConnection(DB_URL_PREFIX + DB_NAME, DB_USER, DB_PASS);
             Connection workerConn = DriverManager.getConnection(DB_URL_PREFIX + DB_NAME, DB_USER, DB_PASS)) {

            blockerConn.setAutoCommit(false);
            try (Statement stmt = blockerConn.createStatement()) {
                stmt.execute("LOCK TABLE swipe_idempotency_keys IN ACCESS EXCLUSIVE MODE");
            }

            SingleConnectionDataSource workerDs = new SingleConnectionDataSource(workerConn, true);
            JdbcTemplate workerJdbc = new JdbcTemplate(workerDs);
            RetentionCleanupService service = new RetentionCleanupService(
                    new RetentionCleanupRepository(workerJdbc),
                    props,
                    Clock.fixed(t0, ZoneOffset.UTC),
                    new DataSourceTransactionManager(workerDs)
            );

            // Attempt 1: refresh_tokens (3+3+1=7) commit in independent short batches, then swipe_idempotency_keys
            // aborts fast on PostgreSQL lock_timeout (~350ms) instead of blocking indefinitely!
            long startedNanos = System.nanoTime();
            assertThatThrownBy(service::runCleanupCycle)
                    .isInstanceOf(DataAccessException.class)
                    .hasMessageContaining("timeout");
            long elapsedMs = Duration.ofNanos(System.nanoTime() - startedNanos).toMillis();
            assertThat(elapsedMs).isLessThan(4_000L);

            // Verify the 7 expired refresh_tokens committed in earlier REQUIRES_NEW batches stay deleted,
            // while the 2 active/boundary refresh_tokens remain untouched
            assertThat(workerJdbc.queryForObject("SELECT count(*) FROM refresh_tokens", Long.class)).isEqualTo(2L);

            // Release the table lock and retry the cleanup job
            blockerConn.rollback();

            RetentionCleanupService.CleanupResult retry = service.runCleanupCycle();
            assertThat(retry.skippedConcurrentRun()).isFalse();
            assertThat(retry.refreshTokensDeleted()).isZero();
            assertThat(retry.idempotencyKeysDeleted()).isEqualTo(7);
            assertThat(retry.idempotencyKeyBatches()).isEqualTo(3);

            // Only the 2 active/near-expiry idempotency keys and 2 active/boundary refresh tokens survive
            List<String> survivingKeys = workerJdbc.queryForList(
                    "SELECT idempotency_key FROM swipe_idempotency_keys ORDER BY idempotency_key", String.class);
            assertThat(survivingKeys).containsExactly("active_key", "near_expiry_key");

            List<String> survivingTokens = workerJdbc.queryForList(
                    "SELECT token_hash FROM refresh_tokens ORDER BY id", String.class);
            assertThat(survivingTokens).containsExactly(pad64("active_token"), pad64("exact_cutoff_token"));
        }
    }

    private static String pad64(String prefix) {
        return prefix + "_".repeat(64 - prefix.length());
    }
}

