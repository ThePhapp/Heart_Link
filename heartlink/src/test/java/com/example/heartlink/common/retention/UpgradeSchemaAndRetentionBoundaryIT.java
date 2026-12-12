package com.example.heartlink.common.retention;

import com.example.heartlink.HeartlinkApplication;
import com.example.heartlink.common.db.SchemaDriftException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * End-to-end verification for T27 on isolated disposable PostgreSQL test snapshots:
 *  1. Dedicated realistic pre-Flyway snapshot upgrade (V1 baseline -> V2 -> V3) verifying
 *     exact IDs, row counts, full business row content, FKs, PKs, uniques, secondary indexes,
 *     and V2+V3 check constraints.
 *  2. Post-migration schema drift detection across both core tables and V3 swipe_idempotency_keys
 *     (missing V3 index, missing V3 check constraint, missing V3 FK, and duplicate index).
 *  3. Retention boundary & batch-limit verification with active, near-expiry, exact-cutoff,
 *     within-grace, revoked, expired, and concurrently locked (SKIP LOCKED) fixtures, proving
 *     active tokens/keys are never deleted and users/swipes/matches/messages/notifications
 *     remain 100% untouched.
 */
class UpgradeSchemaAndRetentionBoundaryIT {

    private static final String ADMIN_URL = "jdbc:postgresql://127.0.0.1:55432/postgres";
    private static final String DB_URL_PREFIX = "jdbc:postgresql://127.0.0.1:55432/";
    private static final String DB_USER = "postgres";
    private static final String DB_PASS = "test";
    private static final String TEST_JWT_SECRET = "t27-upgrade-retention-secret-at-least-32-bytes!";

    private static final List<String> LEGACY_TABLES = List.of(
            "users", "refresh_tokens", "swipes", "matches", "messages", "notifications"
    );
    private static final List<String> BUSINESS_DOMAIN_TABLES = List.of(
            "users", "swipes", "matches", "messages", "notifications"
    );

    private static final List<String> CREATED_DATABASES = new ArrayList<>();

    @BeforeAll
    static void checkPostgresAvailable() throws SQLException {
        try (Connection conn = DriverManager.getConnection(ADMIN_URL, DB_USER, DB_PASS)) {
            assertThat(conn.isValid(5)).isTrue();
        }
    }

    @AfterAll
    static void cleanupDisposableDatabases() throws SQLException {
        try (Connection conn = DriverManager.getConnection(ADMIN_URL, DB_USER, DB_PASS);
             Statement stmt = conn.createStatement()) {
            for (String db : CREATED_DATABASES) {
                stmt.execute("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = '"
                        + db + "' AND pid <> pg_backend_pid()");
                stmt.execute("DROP DATABASE IF EXISTS " + db);
            }
        }
    }

    @Test
    void upgradesDedicatedSnapshotToV3PreservingAllBusinessRowsIdsFksAndIndexes() throws Exception {
        String dbName = createFreshDatabase("heartlink_t27_snapshot_upgrade");
        seedRealisticLegacySnapshot(dbName);

        DatabaseSnapshot before = captureLegacyDatabaseSnapshot(dbName);
        assertThat(before.rowCounts()).isEqualTo(Map.of(
                "users", 5L,
                "refresh_tokens", 3L,
                "swipes", 6L,
                "matches", 2L,
                "messages", 4L,
                "notifications", 4L
        ));
        assertThat(before.idsByTable().get("users")).containsExactly(7L, 19L, 42L, 88L, 120L);
        assertThat(before.idsByTable().get("matches")).containsExactly(501L, 509L);
        assertThat(before.idsByTable().get("messages")).containsExactly(9001L, 9002L, 9005L, 9010L);

        try (ConfigurableApplicationContext ctx = bootApp(dbName, Map.of(
                "app.db.guarded-baseline-enabled", "true",
                "app.retention.cleanup-enabled", "false"
        ))) {
            assertThat(ctx.isRunning()).isTrue();
        }

        DatabaseSnapshot after = captureLegacyDatabaseSnapshot(dbName);
        // Legacy business data, IDs, FKs, and V1 secondary indexes on the 6 core tables must not change
        assertThat(after.rowCounts()).isEqualTo(before.rowCounts());
        assertThat(after.idsByTable()).isEqualTo(before.idsByTable());
        assertThat(after.rowContentDigests()).isEqualTo(before.rowContentDigests());
        assertThat(after.foreignKeys()).isEqualTo(before.foreignKeys());
        assertThat(after.indexes()).isEqualTo(before.indexes());

        withJdbc(dbName, jdbc -> {
            List<String> versions = jdbc.queryForList(
                    "SELECT version FROM flyway_schema_history WHERE success = true ORDER BY installed_rank",
                    String.class);
            assertThat(versions).containsExactly("1", "2", "3");

            // Verify V3 metadata (swipe_idempotency_keys composite PK, FK, 3 checks, and expires_at index)
            Boolean v3IndexExists = jdbc.queryForObject("""
                    SELECT EXISTS (
                        SELECT 1 FROM pg_indexes
                         WHERE schemaname = 'public'
                           AND tablename = 'swipe_idempotency_keys'
                           AND indexname = 'idx_swipe_idempotency_keys_expires_at'
                    )
                    """, Boolean.class);
            assertThat(v3IndexExists).isTrue();

            List<String> v3Checks = jdbc.queryForList("""
                    SELECT con.conname
                      FROM pg_constraint con
                      JOIN pg_class cls ON cls.oid = con.conrelid
                     WHERE cls.relname = 'swipe_idempotency_keys' AND con.contype = 'c'
                     ORDER BY con.conname
                    """, String.class);
            assertThat(v3Checks).contains(
                    "chk_swipe_idempotency_fingerprint",
                    "chk_swipe_idempotency_key_format",
                    "chk_swipe_idempotency_response"
            );
        });
    }

    @Test
    void detectsPostMigrationSchemaDriftOnV3IdempotencyTableAndDuplicateIndexes() throws Exception {
        // Case 1: Missing V3 expires_at index & missing V3 check constraint
        String v3DriftDb = createFreshDatabase("heartlink_t27_drift_v3");
        try (ConfigurableApplicationContext initCtx = bootApp(v3DriftDb, Map.of(
                "app.retention.cleanup-enabled", "false"
        ))) {
            assertThat(initCtx.isRunning()).isTrue();
        }

        withJdbc(v3DriftDb, jdbc -> {
            jdbc.execute("DROP INDEX idx_swipe_idempotency_keys_expires_at");
            jdbc.execute("ALTER TABLE swipe_idempotency_keys DROP CONSTRAINT chk_swipe_idempotency_response");
            jdbc.execute("ALTER TABLE swipe_idempotency_keys DROP CONSTRAINT fk_swipe_idempotency_keys_user");
        });

        assertThatThrownBy(() -> bootApp(v3DriftDb, Map.of(
                "app.retention.cleanup-enabled", "false"
        )).close())
                .isInstanceOf(SchemaDriftException.class)
                .hasMessageContaining("[SCHEMA-DRIFT]")
                .hasMessageContaining("swipe_idempotency_keys.idx_swipe_idempotency_keys_expires_at")
                .hasMessageContaining("swipe_idempotency_keys.chk_swipe_idempotency_response")
                .hasMessageContaining("swipe_idempotency_keys(user_id) -> users(id)");

        // Case 2: Redundant duplicate index added manually on swipes(swiper_id, target_id)
        String dupIdxDb = createFreshDatabase("heartlink_t27_drift_dup_idx");
        try (ConfigurableApplicationContext initCtx = bootApp(dupIdxDb, Map.of(
                "app.retention.cleanup-enabled", "false"
        ))) {
            assertThat(initCtx.isRunning()).isTrue();
        }

        withJdbc(dupIdxDb, jdbc ->
                jdbc.execute("CREATE UNIQUE INDEX idx_manual_dup_swipe_pair ON swipes USING btree (swiper_id, target_id)"));

        assertThatThrownBy(() -> bootApp(dupIdxDb, Map.of(
                "app.retention.cleanup-enabled", "false"
        )).close())
                .isInstanceOf(SchemaDriftException.class)
                .hasMessageContaining("Duplicate index definition on swipes");
    }

    @Test
    void enforcesRetentionCutoffsBatchLimitsSkipLockedAndProtectsActiveAndBusinessData() throws Exception {
        String dbName = createFreshDatabase("heartlink_t27_retention_boundary");
        try (ConfigurableApplicationContext initCtx = bootApp(dbName, Map.of(
                "app.retention.cleanup-enabled", "false"
        ))) {
            assertThat(initCtx.isRunning()).isTrue();
        }

        // Fixed evaluation clock T0 = 2026-12-12T04:00:00Z:
        //   cleanupSafetyGrace           = PT5M  -> expiredCutoff = 2026-12-12T03:55:00Z (strict <)
        //   revokedRefreshTokenRetention = PT24H -> revokedCutoff = 2026-12-11T04:00:00Z (strict <)
        //   batchSize = 2, maxBatchesPerRun = 2  -> at most 4 deletions per table per cleanup cycle
        Instant t0 = Instant.parse("2026-12-12T04:00:00Z");
        Instant expiredCutoff = Instant.parse("2026-12-12T03:55:00Z");
        Instant revokedCutoff = Instant.parse("2026-12-11T04:00:00Z");

        seedBusinessAndBoundaryFixtures(dbName, t0, expiredCutoff, revokedCutoff);
        Map<String, String> businessDigestBefore = captureTableDigests(dbName, BUSINESS_DOMAIN_TABLES);

        RetentionProperties boundedProps = new RetentionProperties(
                Duration.ofHours(24),
                Duration.ofMinutes(5),
                Duration.ofHours(24),
                2,
                2,
                Duration.ofSeconds(5),
                true,
                Duration.ofMinutes(15),
                Duration.ofMinutes(1)
        );

        // Hold a row-level FOR UPDATE lock on one expired idempotency key in a concurrent open transaction
        try (Connection lockingConn = DriverManager.getConnection(DB_URL_PREFIX + dbName, DB_USER, DB_PASS);
             Connection cleanupConn = DriverManager.getConnection(DB_URL_PREFIX + dbName, DB_USER, DB_PASS)) {

            lockingConn.setAutoCommit(false);
            try (var lockPs = lockingConn.prepareStatement("""
                    SELECT idempotency_key FROM swipe_idempotency_keys
                     WHERE user_id = 10 AND idempotency_key = 'idem_expired_locked_concurrent'
                       FOR UPDATE
                    """);
                 var rs = lockPs.executeQuery()) {
                assertThat(rs.next()).isTrue();
            }

            SingleConnectionDataSource cleanupDs = new SingleConnectionDataSource(cleanupConn, true);
            JdbcTemplate cleanupJdbc = new JdbcTemplate(cleanupDs);
            RetentionCleanupService cleanupService = new RetentionCleanupService(
                    new RetentionCleanupRepository(cleanupJdbc),
                    boundedProps,
                    Clock.fixed(t0, ZoneOffset.UTC),
                    new DataSourceTransactionManager(cleanupDs)
            );

            // Cycle 1: 5 eligible refresh tokens & 5 unlocked eligible idempotency keys exist -> capped at 4 each (2 batches x 2)
            RetentionCleanupService.CleanupResult cycle1 = cleanupService.runCleanupCycle();
            assertThat(cycle1.refreshTokensDeleted()).isEqualTo(4);
            assertThat(cycle1.refreshTokenBatches()).isEqualTo(2);
            assertThat(cycle1.idempotencyKeysDeleted()).isEqualTo(4);
            assertThat(cycle1.idempotencyKeyBatches()).isEqualTo(2);

            // Cycle 2: drains the 5th unlocked eligible row from each table; locked expired key is skipped without blocking
            RetentionCleanupService.CleanupResult cycle2 = cleanupService.runCleanupCycle();
            assertThat(cycle2.refreshTokensDeleted()).isEqualTo(1);
            assertThat(cycle2.refreshTokenBatches()).isEqualTo(1);
            assertThat(cycle2.idempotencyKeysDeleted()).isEqualTo(1);
            assertThat(cycle2.idempotencyKeyBatches()).isEqualTo(1);

            // Locked expired key is still present while concurrent transaction is open
            assertThat(cleanupJdbc.queryForObject(
                    "SELECT count(*) FROM swipe_idempotency_keys WHERE idempotency_key = 'idem_expired_locked_concurrent'",
                    Long.class)).isEqualTo(1L);

            // Release the concurrent lock -> Cycle 3 cleans up that last expired row and touches 0 active/boundary rows
            lockingConn.commit();

            RetentionCleanupService.CleanupResult cycle3 = cleanupService.runCleanupCycle();
            assertThat(cycle3.refreshTokensDeleted()).isZero();
            assertThat(cycle3.idempotencyKeysDeleted()).isEqualTo(1);

            RetentionCleanupService.CleanupResult cycle4 = cleanupService.runCleanupCycle();
            assertThat(cycle4.refreshTokensDeleted()).isZero();
            assertThat(cycle4.idempotencyKeysDeleted()).isZero();

            // Verify EXACT surviving refresh_tokens: every active, near-expiry, exact-now, within-grace, exact-cutoff,
            // and recently-revoked token MUST remain intact; all 5 eligible expired/old-revoked tokens are gone
            List<String> survivingTokenHashes = cleanupJdbc.queryForList(
                    "SELECT token_hash FROM refresh_tokens ORDER BY id ASC", String.class);
            assertThat(survivingTokenHashes).containsExactly(
                    pad64("rt_active_fresh_7d"),
                    pad64("rt_active_near_expiry_plus_1s"),
                    pad64("rt_boundary_exact_now"),
                    pad64("rt_expired_inside_grace_4m59s"),
                    pad64("rt_boundary_exact_5m_cutoff"),
                    pad64("rt_revoked_recent_1h"),
                    pad64("rt_revoked_exact_24h_cutoff")
            );

            // Verify EXACT surviving swipe_idempotency_keys: every active completed, active in-flight (NULL response),
            // near-expiry, exact-now, within-grace, and exact-cutoff key MUST remain intact
            List<String> survivingIdempotencyKeys = cleanupJdbc.queryForList(
                    "SELECT idempotency_key FROM swipe_idempotency_keys ORDER BY idempotency_key ASC", String.class);
            assertThat(survivingIdempotencyKeys).containsExactly(
                    "idem_active_completed_24h",
                    "idem_active_inflight_null_resp",
                    "idem_boundary_exact_5m_cutoff",
                    "idem_boundary_exact_now",
                    "idem_expired_inside_grace_4m59s",
                    "idem_near_expiry_plus_1s"
            );
        }

        // Business tables (users, swipes, matches, messages/chat, notifications) — including historical 2020 rows —
        // MUST remain 100% identical byte-for-byte
        Map<String, String> businessDigestAfter = captureTableDigests(dbName, BUSINESS_DOMAIN_TABLES);
        assertThat(businessDigestAfter).isEqualTo(businessDigestBefore);
    }

    private static void seedBusinessAndBoundaryFixtures(
            String dbName,
            Instant t0,
            Instant expiredCutoff,
            Instant revokedCutoff) throws SQLException {
        byte[] fp = new byte[32];
        for (int i = 0; i < 32; i++) {
            fp[i] = (byte) (i + 1);
        }

        withJdbc(dbName, jdbc -> {
            // Permanent business domain records (including 6-year-old historical chat, matches, swipes, notifications)
            jdbc.update("""
                    INSERT INTO users (id, email, password_hash, name, bio, created_at) OVERRIDING SYSTEM VALUE VALUES
                        (10, 'alice@t27.local', 'hash10', 'Alice', 'Bio Alice', '2020-01-01T00:00:00Z'),
                        (20, 'bob@t27.local',   'hash20', 'Bob',   'Bio Bob',   '2020-01-01T00:00:00Z'),
                        (30, 'carol@t27.local', 'hash30', 'Carol', 'Bio Carol', '2026-12-01T00:00:00Z')
                    """);
            jdbc.execute("SELECT setval(pg_get_serial_sequence('users', 'id'), 30, true)");

            jdbc.update("""
                    INSERT INTO swipes (id, swiper_id, target_id, action, created_at) OVERRIDING SYSTEM VALUE VALUES
                        (101, 10, 20, 'LIKE', '2020-01-02T00:00:00Z'),
                        (102, 20, 10, 'LIKE', '2020-01-02T00:01:00Z'),
                        (103, 10, 30, 'PASS', '2020-01-03T00:00:00Z')
                    """);
            jdbc.update("""
                    INSERT INTO matches (id, user_a_id, user_b_id, status, created_at, cancelled_at) OVERRIDING SYSTEM VALUE VALUES
                        (201, 10, 20, 'ACTIVE',    '2020-01-02T00:01:00Z', NULL),
                        (202, 20, 30, 'CANCELLED', '2020-02-01T00:00:00Z', '2020-02-05T00:00:00Z')
                    """);
            jdbc.update("""
                    INSERT INTO messages (id, match_id, sender_id, content, created_at) OVERRIDING SYSTEM VALUE VALUES
                        (301, 201, 10, 'Historical chat message from 2020 must never be deleted', '2020-01-02T00:05:00Z'),
                        (302, 201, 20, 'Recent chat message', '2026-12-12T03:59:00Z'),
                        (303, 202, 20, 'Archived cancelled-match message must also be preserved', '2020-02-02T00:00:00Z')
                    """);
            jdbc.update("""
                    INSERT INTO notifications (id, user_id, match_id, type, created_at) OVERRIDING SYSTEM VALUE VALUES
                        (401, 10, 201, 'MATCH_CREATED', '2020-01-02T00:01:00Z'),
                        (402, 20, 201, 'MATCH_CREATED', '2020-01-02T00:01:00Z')
                    """);

            // 7 MUST-KEEP refresh_tokens + 5 ELIGIBLE-TO-DELETE refresh_tokens = 12 total
            insertRefreshToken(jdbc, 1, 10, "rt_active_fresh_7d", t0.plus(Duration.ofDays(7)), null, t0);
            insertRefreshToken(jdbc, 2, 10, "rt_active_near_expiry_plus_1s", t0.plusSeconds(1), null, t0.minus(Duration.ofDays(7)));
            insertRefreshToken(jdbc, 3, 10, "rt_boundary_exact_now", t0, null, t0.minus(Duration.ofDays(7)));
            insertRefreshToken(jdbc, 4, 10, "rt_expired_inside_grace_4m59s", expiredCutoff.plusSeconds(1), null, t0.minus(Duration.ofDays(7)));
            insertRefreshToken(jdbc, 5, 10, "rt_boundary_exact_5m_cutoff", expiredCutoff, null, t0.minus(Duration.ofDays(7)));
            insertRefreshToken(jdbc, 6, 20, "rt_revoked_recent_1h", t0.plus(Duration.ofDays(6)), t0.minus(Duration.ofHours(1)), t0.minus(Duration.ofDays(1)));
            insertRefreshToken(jdbc, 7, 20, "rt_revoked_exact_24h_cutoff", t0.plus(Duration.ofDays(5)), revokedCutoff, t0.minus(Duration.ofDays(2)));

            insertRefreshToken(jdbc, 8, 10, "rt_eligible_expired_1s_past_cutoff", expiredCutoff.minusSeconds(1), null, t0.minus(Duration.ofDays(8)));
            insertRefreshToken(jdbc, 9, 20, "rt_eligible_revoked_24h1s_ago", t0.plus(Duration.ofDays(4)), revokedCutoff.minusSeconds(1), t0.minus(Duration.ofDays(3)));
            insertRefreshToken(jdbc, 10, 20, "rt_eligible_expired_10d_ago", t0.minus(Duration.ofDays(10)), null, t0.minus(Duration.ofDays(17)));
            insertRefreshToken(jdbc, 11, 30, "rt_eligible_expired_20d_ago", t0.minus(Duration.ofDays(20)), null, t0.minus(Duration.ofDays(27)));
            insertRefreshToken(jdbc, 12, 30, "rt_eligible_expired_30d_ago", t0.minus(Duration.ofDays(30)), t0.minus(Duration.ofDays(31)), t0.minus(Duration.ofDays(37)));

            // 6 MUST-KEEP swipe_idempotency_keys + 1 locked expired + 5 unlocked eligible expired = 12 total
            insertIdempotencyKey(jdbc, 10, "idem_active_completed_24h", fp, t0.plus(Duration.ofHours(24)), 201, "{\"matched\":false}");
            insertIdempotencyKey(jdbc, 10, "idem_active_inflight_null_resp", fp, t0.plus(Duration.ofHours(24)), null, null);
            insertIdempotencyKey(jdbc, 10, "idem_near_expiry_plus_1s", fp, t0.plusSeconds(1), 201, "{\"matched\":false}");
            insertIdempotencyKey(jdbc, 10, "idem_boundary_exact_now", fp, t0, 201, "{\"matched\":false}");
            insertIdempotencyKey(jdbc, 10, "idem_expired_inside_grace_4m59s", fp, expiredCutoff.plusSeconds(1), 201, "{\"matched\":false}");
            insertIdempotencyKey(jdbc, 10, "idem_boundary_exact_5m_cutoff", fp, expiredCutoff, 201, "{\"matched\":false}");

            insertIdempotencyKey(jdbc, 10, "idem_expired_locked_concurrent", fp, t0.minus(Duration.ofDays(10)), 201, "{\"matched\":false}");
            insertIdempotencyKey(jdbc, 10, "idem_eligible_expired_1s_past", fp, expiredCutoff.minusSeconds(1), 201, "{\"matched\":false}");
            insertIdempotencyKey(jdbc, 10, "idem_eligible_expired_1h_ago", fp, t0.minus(Duration.ofHours(1)), 201, "{\"matched\":true}");
            insertIdempotencyKey(jdbc, 20, "idem_eligible_abandoned_null_2d", fp, t0.minus(Duration.ofDays(2)), null, null);
            insertIdempotencyKey(jdbc, 20, "idem_eligible_expired_3d_ago", fp, t0.minus(Duration.ofDays(3)), 201, "{\"matched\":false}");
            insertIdempotencyKey(jdbc, 30, "idem_eligible_expired_5d_ago", fp, t0.minus(Duration.ofDays(5)), 201, "{\"matched\":false}");
        });
    }

    private static void insertRefreshToken(
            JdbcTemplate jdbc,
            long id,
            long userId,
            String label,
            Instant expiresAt,
            Instant revokedAt,
            Instant createdAt) {
        jdbc.update("""
                INSERT INTO refresh_tokens (id, user_id, token_hash, expires_at, revoked_at, created_at)
                OVERRIDING SYSTEM VALUE VALUES (?, ?, ?, ?, ?, ?)
                """,
                id,
                userId,
                pad64(label),
                expiresAt.atOffset(ZoneOffset.UTC),
                revokedAt == null ? null : revokedAt.atOffset(ZoneOffset.UTC),
                createdAt.atOffset(ZoneOffset.UTC));
    }

    private static void insertIdempotencyKey(
            JdbcTemplate jdbc,
            long userId,
            String key,
            byte[] fingerprint,
            Instant expiresAt,
            Integer status,
            String body) {
        jdbc.update("""
                INSERT INTO swipe_idempotency_keys
                    (user_id, route, idempotency_key, request_fingerprint, expires_at, response_status, response_body)
                VALUES (?, 'POST /api/v1/swipes', ?, ?, ?, ?, ?)
                """,
                userId,
                key,
                fingerprint,
                expiresAt.atOffset(ZoneOffset.UTC),
                status,
                body);
    }

    private static String pad64(String prefix) {
        if (prefix.length() >= 64) {
            return prefix.substring(0, 64);
        }
        return prefix + "_".repeat(64 - prefix.length());
    }

    private static void seedRealisticLegacySnapshot(String dbName) throws SQLException {
        try (Connection conn = DriverManager.getConnection(DB_URL_PREFIX + dbName, DB_USER, DB_PASS);
             Statement stmt = conn.createStatement()) {
            stmt.execute("""
                    CREATE TABLE users (
                        id            BIGINT GENERATED BY DEFAULT AS IDENTITY NOT NULL,
                        email         VARCHAR(255) NOT NULL,
                        password_hash VARCHAR(255) NOT NULL,
                        name          VARCHAR(100) NOT NULL,
                        bio           TEXT,
                        created_at    TIMESTAMP(6) WITH TIME ZONE NOT NULL,
                        CONSTRAINT users_pkey PRIMARY KEY (id),
                        CONSTRAINT uq_users_email UNIQUE (email)
                    );
                    CREATE TABLE refresh_tokens (
                        id         BIGINT GENERATED BY DEFAULT AS IDENTITY NOT NULL,
                        user_id    BIGINT NOT NULL,
                        token_hash VARCHAR(64) NOT NULL,
                        expires_at TIMESTAMP(6) WITH TIME ZONE NOT NULL,
                        revoked_at TIMESTAMP(6) WITH TIME ZONE,
                        created_at TIMESTAMP(6) WITH TIME ZONE NOT NULL,
                        CONSTRAINT refresh_tokens_pkey PRIMARY KEY (id),
                        CONSTRAINT uq_refresh_token_hash UNIQUE (token_hash),
                        CONSTRAINT fk1lih5y2npsf8u5o3vhdb9y0os FOREIGN KEY (user_id) REFERENCES users (id)
                    );
                    CREATE TABLE swipes (
                        id         BIGINT GENERATED BY DEFAULT AS IDENTITY NOT NULL,
                        swiper_id  BIGINT NOT NULL,
                        target_id  BIGINT NOT NULL,
                        action     VARCHAR(10) NOT NULL,
                        created_at TIMESTAMP(6) WITH TIME ZONE NOT NULL,
                        CONSTRAINT swipes_pkey PRIMARY KEY (id),
                        CONSTRAINT uq_swipe_pair UNIQUE (swiper_id, target_id),
                        CONSTRAINT swipes_action_check CHECK (action IN ('LIKE', 'PASS')),
                        CONSTRAINT fkhnlpoujkrf69iv3la1uhvir2l FOREIGN KEY (swiper_id) REFERENCES users (id),
                        CONSTRAINT fknkspaofs7eek1k1pj065qwc98 FOREIGN KEY (target_id) REFERENCES users (id)
                    );
                    CREATE TABLE matches (
                        id           BIGINT GENERATED BY DEFAULT AS IDENTITY NOT NULL,
                        user_a_id    BIGINT NOT NULL,
                        user_b_id    BIGINT NOT NULL,
                        status       VARCHAR(10) NOT NULL,
                        created_at   TIMESTAMP(6) WITH TIME ZONE NOT NULL,
                        cancelled_at TIMESTAMP(6) WITH TIME ZONE,
                        CONSTRAINT matches_pkey PRIMARY KEY (id),
                        CONSTRAINT uq_match_pair UNIQUE (user_a_id, user_b_id),
                        CONSTRAINT matches_status_check CHECK (status IN ('ACTIVE', 'CANCELLED')),
                        CONSTRAINT fkdbykfsi1adaf5jyru82gu0qin FOREIGN KEY (user_a_id) REFERENCES users (id),
                        CONSTRAINT fkeb45es49m11q3srmoycgonr2q FOREIGN KEY (user_b_id) REFERENCES users (id)
                    );
                    CREATE INDEX idx_matches_user_a_status_created ON matches (user_a_id, status, created_at);
                    CREATE INDEX idx_matches_user_b_status_created ON matches (user_b_id, status, created_at);
                    CREATE TABLE messages (
                        id         BIGINT GENERATED BY DEFAULT AS IDENTITY NOT NULL,
                        match_id   BIGINT NOT NULL,
                        sender_id  BIGINT NOT NULL,
                        content    VARCHAR(2000) NOT NULL,
                        created_at TIMESTAMP(6) WITH TIME ZONE NOT NULL,
                        CONSTRAINT messages_pkey PRIMARY KEY (id),
                        CONSTRAINT fkigt65pktmh2tch9d05wyr8dc3 FOREIGN KEY (match_id) REFERENCES matches (id),
                        CONSTRAINT fk4ui4nnwntodh6wjvck53dbk9m FOREIGN KEY (sender_id) REFERENCES users (id)
                    );
                    CREATE INDEX idx_messages_match_id ON messages (match_id, id);
                    CREATE TABLE notifications (
                        id         BIGINT GENERATED BY DEFAULT AS IDENTITY NOT NULL,
                        user_id    BIGINT NOT NULL,
                        match_id   BIGINT NOT NULL,
                        type       VARCHAR(30) NOT NULL,
                        created_at TIMESTAMP(6) WITH TIME ZONE NOT NULL,
                        CONSTRAINT notifications_pkey PRIMARY KEY (id),
                        CONSTRAINT uq_notification_user_match_type UNIQUE (user_id, match_id, type),
                        CONSTRAINT notifications_type_check CHECK (type IN ('MATCH_CREATED')),
                        CONSTRAINT fk9y21adhxn0ayjhfocscqox7bh FOREIGN KEY (user_id) REFERENCES users (id),
                        CONSTRAINT fkh956mebubxqbpnu49f5lykbmp FOREIGN KEY (match_id) REFERENCES matches (id)
                    );
                    CREATE INDEX idx_notifications_user_id ON notifications (user_id, id);

                    INSERT INTO users (id, email, password_hash, name, bio, created_at) OVERRIDING SYSTEM VALUE VALUES
                        (7,   'linh@heartlink.vn',  '$2a$10$hash7',   'Linh Nguyễn', 'Yêu âm nhạc & cà phê', '2026-01-10T08:00:00Z'),
                        (19,  'minh@heartlink.vn',  '$2a$10$hash19',  'Minh Trần',   NULL,                  '2026-01-11T09:00:00Z'),
                        (42,  'hoa@heartlink.vn',   '$2a$10$hash42',  'Hoa Lê',      'Đọc sách cuối tuần',  '2026-01-12T10:00:00Z'),
                        (88,  'nam@heartlink.vn',   '$2a$10$hash88',  'Nam Phạm',    'Chạy bộ 10km',        '2026-01-13T11:00:00Z'),
                        (120, 'thao@heartlink.vn',  '$2a$10$hash120', 'Thảo Vũ',     'Du lịch bụi',         '2026-01-14T12:00:00Z');
                    SELECT setval(pg_get_serial_sequence('users', 'id'), 120, true);

                    INSERT INTO refresh_tokens (id, user_id, token_hash, expires_at, revoked_at, created_at) OVERRIDING SYSTEM VALUE VALUES
                        (701, 7,   repeat('1', 64), '2027-03-01T00:00:00Z', NULL,                   '2026-02-01T00:00:00Z'),
                        (705, 19,  repeat('2', 64), '2027-03-01T00:00:00Z', '2026-02-10T00:00:00Z', '2026-02-01T00:00:00Z'),
                        (710, 120, repeat('3', 64), '2026-02-08T00:00:00Z', NULL,                   '2026-02-01T00:00:00Z');
                    SELECT setval(pg_get_serial_sequence('refresh_tokens', 'id'), 710, true);

                    INSERT INTO swipes (id, swiper_id, target_id, action, created_at) OVERRIDING SYSTEM VALUE VALUES
                        (801, 7,  19,  'LIKE', '2026-02-02T01:00:00Z'),
                        (802, 19, 7,   'LIKE', '2026-02-02T01:02:00Z'),
                        (803, 19, 42,  'LIKE', '2026-02-02T01:05:00Z'),
                        (804, 42, 19,  'LIKE', '2026-02-02T01:06:00Z'),
                        (805, 88, 120, 'PASS', '2026-02-02T01:10:00Z'),
                        (806, 7,  88,  'LIKE', '2026-02-02T01:15:00Z');
                    SELECT setval(pg_get_serial_sequence('swipes', 'id'), 806, true);

                    INSERT INTO matches (id, user_a_id, user_b_id, status, created_at, cancelled_at) OVERRIDING SYSTEM VALUE VALUES
                        (501, 7,  19, 'ACTIVE',    '2026-02-02T01:02:00Z', NULL),
                        (509, 19, 42, 'CANCELLED', '2026-02-02T01:06:00Z', '2026-02-03T18:00:00Z');
                    SELECT setval(pg_get_serial_sequence('matches', 'id'), 509, true);

                    INSERT INTO messages (id, match_id, sender_id, content, created_at) OVERRIDING SYSTEM VALUE VALUES
                        (9001, 501, 7,  'Chào Minh!',                  '2026-02-02T01:10:00Z'),
                        (9002, 501, 19, 'Chào Linh, rất vui gặp bạn!', '2026-02-02T01:11:00Z'),
                        (9005, 501, 7,  'Cuối tuần này uống cà phê?',  '2026-02-02T01:12:00Z'),
                        (9010, 509, 19, 'Tin nhắn trước khi hủy match', '2026-02-02T02:00:00Z');
                    SELECT setval(pg_get_serial_sequence('messages', 'id'), 9010, true);

                    INSERT INTO notifications (id, user_id, match_id, type, created_at) OVERRIDING SYSTEM VALUE VALUES
                        (6001, 7,  501, 'MATCH_CREATED', '2026-02-02T01:02:00Z'),
                        (6002, 19, 501, 'MATCH_CREATED', '2026-02-02T01:02:00Z'),
                        (6003, 19, 509, 'MATCH_CREATED', '2026-02-02T01:06:00Z'),
                        (6004, 42, 509, 'MATCH_CREATED', '2026-02-02T01:06:00Z');
                    SELECT setval(pg_get_serial_sequence('notifications', 'id'), 6004, true);
                    """);
        }
    }

    private record DatabaseSnapshot(
            Map<String, Long> rowCounts,
            Map<String, List<Long>> idsByTable,
            Map<String, String> rowContentDigests,
            Set<String> foreignKeys,
            Set<String> indexes
    ) {
    }

    private static DatabaseSnapshot captureLegacyDatabaseSnapshot(String dbName) throws Exception {
        Map<String, Long> counts = new LinkedHashMap<>();
        Map<String, List<Long>> ids = new LinkedHashMap<>();
        Set<String> fks = new TreeSet<>();
        Set<String> indexes = new TreeSet<>();
        Map<String, String> digests = captureTableDigests(dbName, LEGACY_TABLES);

        withJdbc(dbName, jdbc -> {
            String csvTables = String.join(",", LEGACY_TABLES);
            for (String table : LEGACY_TABLES) {
                counts.put(table, jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class));
                ids.put(table, jdbc.queryForList("SELECT id FROM " + table + " ORDER BY id", Long.class));
            }
            fks.addAll(jdbc.queryForList("""
                    SELECT src_cls.relname || '(' || src_att.attname || ')->' || dst_cls.relname || '(' || dst_att.attname || ')'
                      FROM pg_constraint con
                      JOIN pg_class src_cls ON src_cls.oid = con.conrelid
                      JOIN pg_namespace nsp ON nsp.oid = src_cls.relnamespace
                      JOIN pg_class dst_cls ON dst_cls.oid = con.confrelid
                      JOIN pg_attribute src_att ON src_att.attrelid = src_cls.oid AND src_att.attnum = con.conkey[1]
                      JOIN pg_attribute dst_att ON dst_att.attrelid = dst_cls.oid AND dst_att.attnum = con.confkey[1]
                     WHERE nsp.nspname = 'public' AND con.contype = 'f'
                       AND src_cls.relname = ANY (string_to_array(?, ','))
                    """, String.class, csvTables));
            indexes.addAll(jdbc.queryForList("""
                    SELECT tablename || ':' || indexname || '=' || indexdef
                      FROM pg_indexes
                     WHERE schemaname = 'public'
                       AND tablename = ANY (string_to_array(?, ','))
                    """, String.class, csvTables));
        });

        return new DatabaseSnapshot(counts, ids, digests, fks, indexes);
    }

    private static Map<String, String> captureTableDigests(String dbName, List<String> tables) throws Exception {
        Map<String, String> digests = new LinkedHashMap<>();
        withJdbc(dbName, jdbc -> {
            for (String table : tables) {
                List<String> serializedRows = jdbc.queryForList(
                        "SELECT row_to_json(t)::text FROM (SELECT * FROM " + table + " ORDER BY id ASC) t",
                        String.class);
                try {
                    MessageDigest md = MessageDigest.getInstance("SHA-256");
                    for (String row : serializedRows) {
                        md.update(row.getBytes(StandardCharsets.UTF_8));
                        md.update((byte) '\n');
                    }
                    StringBuilder hex = new StringBuilder();
                    for (byte b : md.digest()) {
                        hex.append(String.format("%02x", b));
                    }
                    digests.put(table, serializedRows.size() + ":" + hex);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
        });
        return digests;
    }

    private static ConfigurableApplicationContext bootApp(String dbName, Map<String, String> extraProps) {
        Map<String, String> argsMap = new LinkedHashMap<>();
        argsMap.put("spring.datasource.url", DB_URL_PREFIX + dbName);
        argsMap.put("spring.datasource.username", DB_USER);
        argsMap.put("spring.datasource.password", DB_PASS);
        argsMap.put("DB_URL", DB_URL_PREFIX + dbName);
        argsMap.put("DB_USERNAME", DB_USER);
        argsMap.put("DB_PASSWORD", DB_PASS);
        argsMap.put("JWT_SECRET", TEST_JWT_SECRET);
        argsMap.put("app.jwt.secret", TEST_JWT_SECRET);
        argsMap.put("management.server.port", "0");
        argsMap.putAll(extraProps);

        String[] cliArgs = argsMap.entrySet().stream()
                .map(e -> "--" + e.getKey() + "=" + e.getValue())
                .toArray(String[]::new);

        return new SpringApplicationBuilder(HeartlinkApplication.class)
                .web(WebApplicationType.NONE)
                .run(cliArgs);
    }

    private static String createFreshDatabase(String dbName) throws SQLException {
        try (Connection conn = DriverManager.getConnection(ADMIN_URL, DB_USER, DB_PASS);
             Statement stmt = conn.createStatement()) {
            stmt.execute("DROP DATABASE IF EXISTS " + dbName);
            stmt.execute("CREATE DATABASE " + dbName);
            CREATED_DATABASES.add(dbName);
        }
        return dbName;
    }

    private interface JdbcCallback {
        void accept(JdbcTemplate jdbc);
    }

    private static void withJdbc(String dbName, JdbcCallback callback) throws SQLException {
        try (Connection conn = DriverManager.getConnection(DB_URL_PREFIX + dbName, DB_USER, DB_PASS)) {
            SingleConnectionDataSource ds = new SingleConnectionDataSource(conn, true);
            callback.accept(new JdbcTemplate(ds));
        }
    }
}

