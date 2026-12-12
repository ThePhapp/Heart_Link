package com.example.heartlink.common.retention;

import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RetentionPropertiesAndCleanupTests {

    private static final PlatformTransactionManager NOOP_TX_MANAGER = new PlatformTransactionManager() {
        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            return new SimpleTransactionStatus();
        }

        @Override
        public void commit(TransactionStatus status) {
        }

        @Override
        public void rollback(TransactionStatus status) {
        }
    };

    @Test
    void defaultsMatchApprovedRetentionContractAndRejectInvalidBoundaries() {
        RetentionProperties defaults = RetentionProperties.defaults();
        assertThat(defaults.idempotencyKeyTtl()).isEqualTo(Duration.ofHours(24));
        assertThat(defaults.cleanupSafetyGrace()).isEqualTo(Duration.ofMinutes(5));
        assertThat(defaults.revokedRefreshTokenRetention()).isEqualTo(Duration.ofHours(24));
        assertThat(defaults.batchSize()).isEqualTo(500);
        assertThat(defaults.maxBatchesPerRun()).isEqualTo(10);
        assertThat(defaults.batchTransactionTimeout()).isEqualTo(Duration.ofSeconds(5));

        assertThatThrownBy(() -> new RetentionProperties(
                Duration.ofSeconds(30), Duration.ofMinutes(5), Duration.ofHours(24),
                500, 10, Duration.ofSeconds(5), true, Duration.ofMinutes(15), Duration.ofMinutes(2)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("idempotency-key-ttl");

        assertThatThrownBy(() -> new RetentionProperties(
                Duration.ofHours(24), Duration.ofSeconds(-1), Duration.ofHours(24),
                500, 10, Duration.ofSeconds(5), true, Duration.ofMinutes(15), Duration.ofMinutes(2)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cleanup-safety-grace");

        assertThatThrownBy(() -> new RetentionProperties(
                Duration.ofHours(24), Duration.ofMinutes(10), Duration.ofMinutes(5),
                500, 10, Duration.ofSeconds(5), true, Duration.ofMinutes(15), Duration.ofMinutes(2)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("revoked-refresh-token-retention");

        assertThatThrownBy(() -> new RetentionProperties(
                Duration.ofHours(24), Duration.ofMinutes(5), Duration.ofHours(24),
                0, 10, Duration.ofSeconds(5), true, Duration.ofMinutes(15), Duration.ofMinutes(2)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("batch-size");

        assertThatThrownBy(() -> new RetentionProperties(
                Duration.ofHours(24), Duration.ofMinutes(5), Duration.ofHours(24),
                500, 0, Duration.ofSeconds(5), true, Duration.ofMinutes(15), Duration.ofMinutes(2)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("max-batches-per-run");

        assertThatThrownBy(() -> new RetentionProperties(
                Duration.ofHours(24), Duration.ofMinutes(5), Duration.ofHours(24),
                500, 10, Duration.ofMillis(50), true, Duration.ofMinutes(15), Duration.ofMinutes(2)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("batch-transaction-timeout");

        assertThatThrownBy(() -> new RetentionProperties(
                Duration.ofHours(24), Duration.ofMinutes(5), Duration.ofHours(24),
                500, 10, Duration.ofSeconds(90), true, Duration.ofMinutes(15), Duration.ofMinutes(2)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("batch-transaction-timeout");
    }

    @Test
    void cleanupCycleComputesExactCutoffsAppliesLocalTimeoutsCapsMaxBatchesAndStopsEarlyOnPartialBatch() {
        Instant now = Instant.parse("2026-12-12T04:00:00Z");
        Clock fixedClock = Clock.fixed(now, ZoneOffset.UTC);
        RetentionProperties props = new RetentionProperties(
                Duration.ofHours(24),
                Duration.ofMinutes(5),
                Duration.ofHours(24),
                3,
                3,
                Duration.ofSeconds(2),
                true,
                Duration.ofMinutes(15),
                Duration.ofMinutes(1)
        );
        RetentionCleanupRepository repo = mock(RetentionCleanupRepository.class);

        OffsetDateTime expectedExpiredCutoff = OffsetDateTime.parse("2026-12-12T03:55:00Z");
        OffsetDateTime expectedRevokedCutoff = OffsetDateTime.parse("2026-12-11T04:00:00Z");

        when(repo.deleteEligibleRefreshTokensBatch(expectedExpiredCutoff, expectedRevokedCutoff, 3))
                .thenReturn(3, 3, 3);
        when(repo.deleteExpiredIdempotencyKeysBatch(expectedExpiredCutoff, 3))
                .thenReturn(3, 1);

        RetentionCleanupService service = new RetentionCleanupService(repo, props, fixedClock, NOOP_TX_MANAGER);
        RetentionCleanupService.CleanupResult result = service.runCleanupCycle();

        assertThat(result.evaluatedAt()).isEqualTo(now);
        assertThat(result.expiredCutoff()).isEqualTo(Instant.parse("2026-12-12T03:55:00Z"));
        assertThat(result.revokedRefreshCutoff()).isEqualTo(Instant.parse("2026-12-11T04:00:00Z"));
        assertThat(result.refreshTokensDeleted()).isEqualTo(9);
        assertThat(result.refreshTokenBatches()).isEqualTo(3);
        assertThat(result.idempotencyKeysDeleted()).isEqualTo(4);
        assertThat(result.idempotencyKeyBatches()).isEqualTo(2);
        assertThat(result.skippedConcurrentRun()).isFalse();

        verify(repo, times(5)).applyLocalBatchTimeouts(2_000L);
        verify(repo, times(3)).deleteEligibleRefreshTokensBatch(expectedExpiredCutoff, expectedRevokedCutoff, 3);
        verify(repo, times(2)).deleteExpiredIdempotencyKeysBatch(expectedExpiredCutoff, 3);
    }

    @Test
    void midCycleFailureReleasesGuardAndRetryDrainsRemainingBatches() {
        Instant now = Instant.parse("2026-12-12T05:00:00Z");
        Clock fixedClock = Clock.fixed(now, ZoneOffset.UTC);
        RetentionProperties props = new RetentionProperties(
                Duration.ofHours(24),
                Duration.ofMinutes(5),
                Duration.ofHours(24),
                2,
                5,
                Duration.ofSeconds(1),
                true,
                Duration.ofMinutes(15),
                Duration.ofMinutes(1)
        );
        RetentionCleanupRepository repo = mock(RetentionCleanupRepository.class);
        OffsetDateTime expCutoff = OffsetDateTime.parse("2026-12-12T04:55:00Z");
        OffsetDateTime revCutoff = OffsetDateTime.parse("2026-12-11T05:00:00Z");

        // Run 1: batch 1 deletes 2, batch 2 throws transient timeout; Run 2 (retry): deletes 2 + 1 = 3
        when(repo.deleteEligibleRefreshTokensBatch(expCutoff, revCutoff, 2))
                .thenReturn(2)
                .thenThrow(new QueryTimeoutException("Simulated lock_timeout on batch 2"))
                .thenReturn(2, 1);
        when(repo.deleteExpiredIdempotencyKeysBatch(expCutoff, 2))
                .thenReturn(2, 0);

        RetentionCleanupService service = new RetentionCleanupService(repo, props, fixedClock, NOOP_TX_MANAGER);

        assertThatThrownBy(service::runCleanupCycle)
                .isInstanceOf(QueryTimeoutException.class);

        // Retry immediately succeeds because running flag was released cleanly in finally
        RetentionCleanupService.CleanupResult retryResult = service.runCleanupCycle();
        assertThat(retryResult.skippedConcurrentRun()).isFalse();
        assertThat(retryResult.refreshTokensDeleted()).isEqualTo(3);
        assertThat(retryResult.refreshTokenBatches()).isEqualTo(2);
        assertThat(retryResult.idempotencyKeysDeleted()).isEqualTo(2);
        assertThat(retryResult.idempotencyKeyBatches()).isEqualTo(1);
    }

    @Test
    void overlappingConcurrentTriggerSkipsWithoutBlocking() throws Exception {
        Instant now = Instant.parse("2026-12-12T05:00:00Z");
        RetentionProperties props = new RetentionProperties(
                Duration.ofHours(24), Duration.ofMinutes(5), Duration.ofHours(24),
                10, 2, Duration.ofSeconds(5), true, Duration.ofMinutes(15), Duration.ofMinutes(1));
        RetentionCleanupRepository repo = mock(RetentionCleanupRepository.class);

        CountDownLatch insideBatch = new CountDownLatch(1);
        CountDownLatch releaseBatch = new CountDownLatch(1);

        when(repo.deleteEligibleRefreshTokensBatch(any(), any(), eq(10))).thenAnswer(inv -> {
            insideBatch.countDown();
            assertThat(releaseBatch.await(5, TimeUnit.SECONDS)).isTrue();
            return 0;
        });
        when(repo.deleteExpiredIdempotencyKeysBatch(any(), eq(10))).thenReturn(0);

        RetentionCleanupService service = new RetentionCleanupService(
                repo, props, Clock.fixed(now, ZoneOffset.UTC), NOOP_TX_MANAGER);
        AtomicReference<RetentionCleanupService.CleanupResult> overlappingResult = new AtomicReference<>();

        try (var pool = Executors.newSingleThreadExecutor()) {
            var firstFuture = pool.submit(service::runCleanupCycle);
            assertThat(insideBatch.await(5, TimeUnit.SECONDS)).isTrue();

            // Second trigger while first is active returns immediately with skippedConcurrentRun=true
            overlappingResult.set(service.runCleanupCycle());
            assertThat(overlappingResult.get().skippedConcurrentRun()).isTrue();

            releaseBatch.countDown();
            assertThat(firstFuture.get(5, TimeUnit.SECONDS).skippedConcurrentRun()).isFalse();
        }
    }

    @Test
    void scheduledCleanupDoesNothingWhenDisabled() {
        RetentionCleanupRepository repo = mock(RetentionCleanupRepository.class);
        RetentionProperties disabledProps = new RetentionProperties(
                Duration.ofHours(24),
                Duration.ofMinutes(5),
                Duration.ofHours(24),
                100,
                5,
                Duration.ofSeconds(5),
                false,
                Duration.ofMinutes(15),
                Duration.ofMinutes(1)
        );
        RetentionCleanupService service = new RetentionCleanupService(
                repo, disabledProps, Clock.systemUTC(), NOOP_TX_MANAGER);

        service.runScheduledCleanup();

        verify(repo, never()).deleteEligibleRefreshTokensBatch(any(), any(), eq(100));
        verify(repo, never()).deleteExpiredIdempotencyKeysBatch(any(), eq(100));
    }
}
