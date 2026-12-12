package com.example.heartlink.common.retention;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Executes bounded, short-transaction retention cleanup cycles exclusively on
 * {@code refresh_tokens} and {@code swipe_idempotency_keys}.
 *
 * <p>Guarantees:
 * <ul>
 *   <li>Single-flight execution via {@link AtomicBoolean} so overlapping triggers never pile up connections.</li>
 *   <li>Each batch runs in an independent {@code PROPAGATION_REQUIRES_NEW} transaction with both Spring
 *       transaction timeout and PostgreSQL {@code SET LOCAL lock_timeout / statement_timeout} plus
 *       {@code FOR UPDATE SKIP LOCKED}, preventing unbounded lock or transaction holding.</li>
 *   <li>Partial progress from earlier batches remains committed if a later batch hits a transient timeout
 *       or DB error, allowing subsequent retries to finish cleanly.</li>
 *   <li>Domain tables ({@code users}, {@code swipes}, {@code matches}, {@code messages},
 *       {@code notifications}) are never modified or deleted.</li>
 * </ul>
 */
@Service
public class RetentionCleanupService {

    private static final Logger log = LoggerFactory.getLogger(RetentionCleanupService.class);

    private final RetentionCleanupRepository repository;
    private final RetentionProperties properties;
    private final Clock clock;
    private final TransactionTemplate batchTx;
    private final long batchTimeoutMillis;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public RetentionCleanupService(
            RetentionCleanupRepository repository,
            RetentionProperties properties,
            Clock clock,
            PlatformTransactionManager transactionManager) {
        this.repository = Objects.requireNonNull(repository, "repository is required");
        this.properties = Objects.requireNonNull(properties, "properties is required");
        this.clock = Objects.requireNonNull(clock, "clock is required");
        this.batchTimeoutMillis = properties.batchTransactionTimeout().toMillis();

        TransactionTemplate template = new TransactionTemplate(
                Objects.requireNonNull(transactionManager, "transactionManager is required"));
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        int txTimeoutSeconds = (int) Math.max(1L, (this.batchTimeoutMillis + 999L) / 1000L);
        template.setTimeout(txTimeoutSeconds);
        this.batchTx = template;
    }

    public record CleanupResult(
            Instant evaluatedAt,
            Instant expiredCutoff,
            Instant revokedRefreshCutoff,
            int refreshTokensDeleted,
            int refreshTokenBatches,
            int idempotencyKeysDeleted,
            int idempotencyKeyBatches,
            boolean skippedConcurrentRun
    ) {
        public CleanupResult(
                Instant evaluatedAt,
                Instant expiredCutoff,
                Instant revokedRefreshCutoff,
                int refreshTokensDeleted,
                int refreshTokenBatches,
                int idempotencyKeysDeleted,
                int idempotencyKeyBatches) {
            this(
                    evaluatedAt,
                    expiredCutoff,
                    revokedRefreshCutoff,
                    refreshTokensDeleted,
                    refreshTokenBatches,
                    idempotencyKeysDeleted,
                    idempotencyKeyBatches,
                    false
            );
        }
    }

    @Scheduled(
            fixedDelayString = "${app.retention.cleanup-interval:PT15M}",
            initialDelayString = "${app.retention.cleanup-initial-delay:PT2M}"
    )
    public void runScheduledCleanup() {
        if (!properties.cleanupEnabled()) {
            return;
        }
        try {
            CleanupResult result = runCleanupCycle();
            if (result.skippedConcurrentRun()) {
                log.debug("Skipped overlapping retention cleanup trigger while previous cycle is active.");
                return;
            }
            if (result.refreshTokensDeleted() > 0 || result.idempotencyKeysDeleted() > 0) {
                log.info("Retention cleanup deleted {} refresh_tokens ({} batch(es)) and {} swipe_idempotency_keys ({} batch(es)) with expiredCutoff={}",
                        result.refreshTokensDeleted(),
                        result.refreshTokenBatches(),
                        result.idempotencyKeysDeleted(),
                        result.idempotencyKeyBatches(),
                        result.expiredCutoff());
            }
        } catch (RuntimeException ex) {
            log.warn("Retention cleanup cycle aborted cleanly and will retry on next schedule: {}", ex.getMessage());
        }
    }

    /**
     * Runs one bounded cleanup cycle at {@code clock.instant()}, executing at most
     * {@code maxBatchesPerRun} independent short transactions of size {@code batchSize}
     * for {@code refresh_tokens} and {@code swipe_idempotency_keys}.
     */
    public CleanupResult runCleanupCycle() {
        Instant now = clock.instant();
        Instant expiredCutoff = now.minus(properties.cleanupSafetyGrace());
        Instant revokedRefreshCutoff = now.minus(properties.revokedRefreshTokenRetention());

        if (!running.compareAndSet(false, true)) {
            return new CleanupResult(now, expiredCutoff, revokedRefreshCutoff, 0, 0, 0, 0, true);
        }

        try {
            OffsetDateTime expiredCutoffUtc = expiredCutoff.atOffset(ZoneOffset.UTC);
            OffsetDateTime revokedCutoffUtc = revokedRefreshCutoff.atOffset(ZoneOffset.UTC);
            int batchSize = properties.batchSize();
            int maxBatches = properties.maxBatchesPerRun();

            int totalTokensDeleted = 0;
            int tokenBatches = 0;
            for (int i = 0; i < maxBatches; i++) {
                Integer deletedObj = batchTx.execute(status -> {
                    repository.applyLocalBatchTimeouts(batchTimeoutMillis);
                    return repository.deleteEligibleRefreshTokensBatch(expiredCutoffUtc, revokedCutoffUtc, batchSize);
                });
                int deleted = deletedObj == null ? 0 : deletedObj;
                if (deleted > 0) {
                    totalTokensDeleted += deleted;
                    tokenBatches++;
                }
                if (deleted < batchSize) {
                    break;
                }
            }

            int totalKeysDeleted = 0;
            int keyBatches = 0;
            for (int i = 0; i < maxBatches; i++) {
                Integer deletedObj = batchTx.execute(status -> {
                    repository.applyLocalBatchTimeouts(batchTimeoutMillis);
                    return repository.deleteExpiredIdempotencyKeysBatch(expiredCutoffUtc, batchSize);
                });
                int deleted = deletedObj == null ? 0 : deletedObj;
                if (deleted > 0) {
                    totalKeysDeleted += deleted;
                    keyBatches++;
                }
                if (deleted < batchSize) {
                    break;
                }
            }

            return new CleanupResult(
                    now,
                    expiredCutoff,
                    revokedRefreshCutoff,
                    totalTokensDeleted,
                    tokenBatches,
                    totalKeysDeleted,
                    keyBatches,
                    false
            );
        } finally {
            running.set(false);
        }
    }
}
