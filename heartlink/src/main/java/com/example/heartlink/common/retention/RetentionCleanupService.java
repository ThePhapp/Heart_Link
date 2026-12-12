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

/**
 * Executes bounded, short-transaction retention cleanup cycles exclusively on
 * {@code refresh_tokens} and {@code swipe_idempotency_keys}.
 *
 * <p>Domain tables ({@code users}, {@code swipes}, {@code matches}, {@code messages},
 * {@code notifications}) are never modified or deleted by this service.
 */
@Service
public class RetentionCleanupService {

    private static final Logger log = LoggerFactory.getLogger(RetentionCleanupService.class);

    private final RetentionCleanupRepository repository;
    private final RetentionProperties properties;
    private final Clock clock;
    private final TransactionTemplate batchTx;

    public RetentionCleanupService(
            RetentionCleanupRepository repository,
            RetentionProperties properties,
            Clock clock,
            PlatformTransactionManager transactionManager) {
        this.repository = Objects.requireNonNull(repository, "repository is required");
        this.properties = Objects.requireNonNull(properties, "properties is required");
        this.clock = Objects.requireNonNull(clock, "clock is required");
        TransactionTemplate template = new TransactionTemplate(
                Objects.requireNonNull(transactionManager, "transactionManager is required"));
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.batchTx = template;
    }

    public record CleanupResult(
            Instant evaluatedAt,
            Instant expiredCutoff,
            Instant revokedRefreshCutoff,
            int refreshTokensDeleted,
            int refreshTokenBatches,
            int idempotencyKeysDeleted,
            int idempotencyKeyBatches
    ) {
    }

    @Scheduled(
            fixedDelayString = "${app.retention.cleanup-interval:PT15M}",
            initialDelayString = "${app.retention.cleanup-initial-delay:PT2M}"
    )
    public void runScheduledCleanup() {
        if (!properties.cleanupEnabled()) {
            return;
        }
        CleanupResult result = runCleanupCycle();
        if (result.refreshTokensDeleted() > 0 || result.idempotencyKeysDeleted() > 0) {
            log.info("Retention cleanup deleted {} refresh_tokens ({} batch(es)) and {} swipe_idempotency_keys ({} batch(es)) with expiredCutoff={}",
                    result.refreshTokensDeleted(),
                    result.refreshTokenBatches(),
                    result.idempotencyKeysDeleted(),
                    result.idempotencyKeyBatches(),
                    result.expiredCutoff());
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

        OffsetDateTime expiredCutoffUtc = expiredCutoff.atOffset(ZoneOffset.UTC);
        OffsetDateTime revokedCutoffUtc = revokedRefreshCutoff.atOffset(ZoneOffset.UTC);
        int batchSize = properties.batchSize();
        int maxBatches = properties.maxBatchesPerRun();

        int totalTokensDeleted = 0;
        int tokenBatches = 0;
        for (int i = 0; i < maxBatches; i++) {
            Integer deletedObj = batchTx.execute(status ->
                    repository.deleteEligibleRefreshTokensBatch(expiredCutoffUtc, revokedCutoffUtc, batchSize));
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
            Integer deletedObj = batchTx.execute(status ->
                    repository.deleteExpiredIdempotencyKeysBatch(expiredCutoffUtc, batchSize));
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
                keyBatches
        );
    }
}

