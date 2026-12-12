package com.example.heartlink.common.retention;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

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

        assertThatThrownBy(() -> new RetentionProperties(
                Duration.ofSeconds(30), Duration.ofMinutes(5), Duration.ofHours(24),
                500, 10, true, Duration.ofMinutes(15), Duration.ofMinutes(2)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("idempotency-key-ttl");

        assertThatThrownBy(() -> new RetentionProperties(
                Duration.ofHours(24), Duration.ofSeconds(-1), Duration.ofHours(24),
                500, 10, true, Duration.ofMinutes(15), Duration.ofMinutes(2)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cleanup-safety-grace");

        assertThatThrownBy(() -> new RetentionProperties(
                Duration.ofHours(24), Duration.ofMinutes(10), Duration.ofMinutes(5),
                500, 10, true, Duration.ofMinutes(15), Duration.ofMinutes(2)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("revoked-refresh-token-retention");

        assertThatThrownBy(() -> new RetentionProperties(
                Duration.ofHours(24), Duration.ofMinutes(5), Duration.ofHours(24),
                0, 10, true, Duration.ofMinutes(15), Duration.ofMinutes(2)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("batch-size");

        assertThatThrownBy(() -> new RetentionProperties(
                Duration.ofHours(24), Duration.ofMinutes(5), Duration.ofHours(24),
                500, 0, true, Duration.ofMinutes(15), Duration.ofMinutes(2)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("max-batches-per-run");
    }

    @Test
    void cleanupCycleComputesExactCutoffsCapsMaxBatchesAndStopsEarlyOnPartialBatch() {
        Instant now = Instant.parse("2026-12-12T04:00:00Z");
        Clock fixedClock = Clock.fixed(now, ZoneOffset.UTC);
        RetentionProperties props = new RetentionProperties(
                Duration.ofHours(24),
                Duration.ofMinutes(5),
                Duration.ofHours(24),
                3,
                3,
                true,
                Duration.ofMinutes(15),
                Duration.ofMinutes(1)
        );
        RetentionCleanupRepository repo = mock(RetentionCleanupRepository.class);

        OffsetDateTime expectedExpiredCutoff = OffsetDateTime.parse("2026-12-12T03:55:00Z");
        OffsetDateTime expectedRevokedCutoff = OffsetDateTime.parse("2026-12-11T04:00:00Z");

        // Refresh tokens hit maxBatchesPerRun (3 full batches of 3 = 9 deleted)
        when(repo.deleteEligibleRefreshTokensBatch(expectedExpiredCutoff, expectedRevokedCutoff, 3))
                .thenReturn(3, 3, 3);
        // Idempotency keys stop early on 2nd partial batch (3 + 1 = 4 deleted, no 3rd query)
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

        verify(repo, times(3)).deleteEligibleRefreshTokensBatch(expectedExpiredCutoff, expectedRevokedCutoff, 3);
        verify(repo, times(2)).deleteExpiredIdempotencyKeysBatch(expectedExpiredCutoff, 3);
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

