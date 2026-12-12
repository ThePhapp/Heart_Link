package com.example.heartlink.common.retention;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Retention and bounded-cleanup policy exclusively for ephemeral operational state
 * ({@code refresh_tokens} and {@code swipe_idempotency_keys}).
 *
 * <p>Business tables ({@code users}, {@code swipes}, {@code matches}, {@code messages},
 * {@code notifications}) are permanent domain records and are NEVER eligible for cleanup.
 *
 * <ul>
 *   <li>{@code idempotencyKeyTtl} — lifetime assigned on creation of {@code swipe_idempotency_keys}
 *       (default {@code PT24H}; refresh token creation TTL comes from {@code app.jwt.refresh-expires-in}).</li>
 *   <li>{@code cleanupSafetyGrace} — clock-skew and boundary buffer subtracted from {@code now}
 *       so expired cleanup strictly requires {@code expires_at < (now - cleanupSafetyGrace)}
 *       (default {@code PT5M}). Active, near-expiry, exact-now, and within-grace rows are excluded.</li>
 *   <li>{@code revokedRefreshTokenRetention} — short-term audit retention for explicitly revoked
 *       or rotated refresh tokens ({@code revoked_at IS NOT NULL AND revoked_at < (now - revokedRefreshTokenRetention)},
 *       default {@code PT24H}, must be {@code >= cleanupSafetyGrace}).</li>
 *   <li>{@code batchSize} — maximum rows deleted per short transaction per table ({@code 1..10_000}, default {@code 500}).</li>
 *   <li>{@code maxBatchesPerRun} — maximum batches drained per cleanup cycle per table ({@code 1..100}, default {@code 10}).</li>
 * </ul>
 */
@ConfigurationProperties(prefix = "app.retention")
public record RetentionProperties(
        Duration idempotencyKeyTtl,
        Duration cleanupSafetyGrace,
        Duration revokedRefreshTokenRetention,
        int batchSize,
        int maxBatchesPerRun,
        Duration batchTransactionTimeout,
        boolean cleanupEnabled,
        Duration cleanupInterval,
        Duration cleanupInitialDelay
) {
    public static final int MAX_BATCH_SIZE = 10_000;
    public static final int MAX_BATCHES_PER_RUN = 100;
    public static final Duration MIN_IDEMPOTENCY_TTL = Duration.ofMinutes(1);
    public static final Duration MIN_BATCH_TX_TIMEOUT = Duration.ofMillis(200);
    public static final Duration MAX_BATCH_TX_TIMEOUT = Duration.ofSeconds(60);

    public RetentionProperties {
        if (idempotencyKeyTtl == null || idempotencyKeyTtl.compareTo(MIN_IDEMPOTENCY_TTL) < 0) {
            throw new IllegalArgumentException("app.retention.idempotency-key-ttl must be at least PT1M");
        }
        if (cleanupSafetyGrace == null || cleanupSafetyGrace.isNegative()) {
            throw new IllegalArgumentException("app.retention.cleanup-safety-grace must not be negative");
        }
        if (revokedRefreshTokenRetention == null
                || revokedRefreshTokenRetention.isNegative()
                || revokedRefreshTokenRetention.compareTo(cleanupSafetyGrace) < 0) {
            throw new IllegalArgumentException(
                    "app.retention.revoked-refresh-token-retention must be >= app.retention.cleanup-safety-grace");
        }
        if (batchSize < 1 || batchSize > MAX_BATCH_SIZE) {
            throw new IllegalArgumentException(
                    "app.retention.batch-size must be between 1 and " + MAX_BATCH_SIZE);
        }
        if (maxBatchesPerRun < 1 || maxBatchesPerRun > MAX_BATCHES_PER_RUN) {
            throw new IllegalArgumentException(
                    "app.retention.max-batches-per-run must be between 1 and " + MAX_BATCHES_PER_RUN);
        }
        if (batchTransactionTimeout == null) {
            batchTransactionTimeout = Duration.ofSeconds(5);
        }
        if (batchTransactionTimeout.compareTo(MIN_BATCH_TX_TIMEOUT) < 0
                || batchTransactionTimeout.compareTo(MAX_BATCH_TX_TIMEOUT) > 0) {
            throw new IllegalArgumentException(
                    "app.retention.batch-transaction-timeout must be between PT0.2S and PT60S");
        }
        if (cleanupInterval == null || cleanupInterval.isZero() || cleanupInterval.isNegative()) {
            throw new IllegalArgumentException("app.retention.cleanup-interval must be positive");
        }
        if (cleanupInitialDelay == null || cleanupInitialDelay.isNegative()) {
            throw new IllegalArgumentException("app.retention.cleanup-initial-delay must not be negative");
        }
    }

    public static RetentionProperties defaults() {
        return new RetentionProperties(
                Duration.ofHours(24),
                Duration.ofMinutes(5),
                Duration.ofHours(24),
                500,
                10,
                Duration.ofSeconds(5),
                true,
                Duration.ofMinutes(15),
                Duration.ofMinutes(2)
        );
    }
}

