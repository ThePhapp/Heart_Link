package com.example.heartlink.common.retention;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;

/**
 * Bounded-batch deletion queries strictly scoped to {@code refresh_tokens} and
 * {@code swipe_idempotency_keys}.
 *
 * <p>Uses {@code FOR UPDATE SKIP LOCKED} so cleanup never blocks or races against
 * concurrent authentication or idempotent swipe reservations, and strict {@code <}
 * cutoff predicates so active, near-expiry, and exact-boundary rows are never selected.
 */
@Repository
public class RetentionCleanupRepository {

    private final JdbcTemplate jdbc;

    public RetentionCleanupRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Applies transaction-local PostgreSQL lock and statement timeouts so a cleanup batch
     * can never hold a transaction or wait on a relation/row lock indefinitely.
     * Automatically resets when the surrounding {@code REQUIRES_NEW} batch transaction ends.
     */
    public void applyLocalBatchTimeouts(long timeoutMillis) {
        long statementMs = Math.max(200L, Math.min(60_000L, timeoutMillis));
        long lockMs = Math.max(100L, statementMs / 2L);
        jdbc.execute("SET LOCAL lock_timeout = '" + lockMs + "ms'");
        jdbc.execute("SET LOCAL statement_timeout = '" + statementMs + "ms'");
    }

    /**
     * Deletes at most {@code batchSize} refresh tokens whose {@code expires_at} is strictly
     * before {@code expiredCutoff} OR whose {@code revoked_at} is non-null and strictly before
     * {@code revokedCutoff}. Active tokens ({@code revoked_at IS NULL AND expires_at >= expiredCutoff})
     * are structurally excluded.
     */
    public int deleteEligibleRefreshTokensBatch(
            OffsetDateTime expiredCutoff,
            OffsetDateTime revokedCutoff,
            int batchSize) {
        return jdbc.update("""
                WITH doomed AS (
                    SELECT id
                      FROM refresh_tokens
                     WHERE expires_at < ?
                        OR (revoked_at IS NOT NULL AND revoked_at < ?)
                     ORDER BY id ASC
                     LIMIT ?
                     FOR UPDATE SKIP LOCKED
                )
                DELETE FROM refresh_tokens rt
                 USING doomed
                 WHERE rt.id = doomed.id
                """, expiredCutoff, revokedCutoff, batchSize);
    }

    /**
     * Deletes at most {@code batchSize} swipe idempotency keys whose {@code expires_at} is
     * strictly before {@code expiredCutoff}, ordered oldest-first on
     * {@code idx_swipe_idempotency_keys_expires_at} and skipping any row locked by an
     * in-flight reservation transaction.
     */
    public int deleteExpiredIdempotencyKeysBatch(OffsetDateTime expiredCutoff, int batchSize) {
        return jdbc.update("""
                WITH doomed AS (
                    SELECT user_id, route, idempotency_key
                      FROM swipe_idempotency_keys
                     WHERE expires_at < ?
                     ORDER BY expires_at ASC, user_id ASC, route ASC, idempotency_key ASC
                     LIMIT ?
                     FOR UPDATE SKIP LOCKED
                )
                DELETE FROM swipe_idempotency_keys k
                 USING doomed
                 WHERE k.user_id = doomed.user_id
                   AND k.route = doomed.route
                   AND k.idempotency_key = doomed.idempotency_key
                """, expiredCutoff, batchSize);
    }
}

