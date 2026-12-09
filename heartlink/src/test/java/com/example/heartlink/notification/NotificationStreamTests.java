package com.example.heartlink.notification;

import com.example.heartlink.common.observability.MetricPort;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NotificationStreamTests {
    private static final Instant EXPIRY = Instant.now().plusSeconds(60);

    @Test
    void userEventPortRoutesDummyEventsOnlyToMatchingUser() throws Exception {
        var listener = NotificationStream.class.getMethod("onNotificationsCreated", NotificationsCreated.class)
                .getAnnotation(TransactionalEventListener.class);
        assertThat(listener.phase()).isEqualTo(TransactionPhase.AFTER_COMMIT);

        var fixture = new Fixture(4, 16, 10, 2);
        try {
            RecordingEmitter firstUser = (RecordingEmitter) fixture.stream.subscribe(11L, EXPIRY);
            RecordingEmitter otherUser = (RecordingEmitter) fixture.stream.subscribe(22L, EXPIRY);
            assertThat(firstUser.sent.await(1, TimeUnit.SECONDS)).isTrue();
            assertThat(otherUser.sent.await(1, TimeUnit.SECONDS)).isTrue();
            assertThat(firstUser.sendCount.get()).isEqualTo(1);

            fixture.stream.publish(11L, "event-1", "dummy.created", Map.of("id", 7));

            assertThat(firstUser.twoSends.await(1, TimeUnit.SECONDS)).isTrue();
            assertThat(firstUser.sendCount.get()).isEqualTo(2);
            assertThat(otherUser.sendCount.get()).isEqualTo(1);
        } finally {
            fixture.close();
        }
    }

    @Test
    void enforcesPerUserAndGlobalConnectionCapsAndCleansUpRepeatedly() throws Exception {
        var fixture = new Fixture(2, 8, 2, 1);
        try {
            SseEmitter first = fixture.stream.subscribe(11L, EXPIRY);
            assertThatThrownBy(() -> fixture.stream.subscribe(11L, EXPIRY))
                    .isInstanceOfSatisfying(com.example.heartlink.common.error.ApiException.class,
                            exception -> assertThat(exception.getCode()).isEqualTo("STREAM_CONNECTION_LIMIT"));
            SseEmitter second = fixture.stream.subscribe(22L, EXPIRY);
            assertThatThrownBy(() -> fixture.stream.subscribe(33L, EXPIRY))
                    .isInstanceOfSatisfying(com.example.heartlink.common.error.ApiException.class,
                            exception -> assertThat(exception.getCode()).isEqualTo("STREAM_CONNECTION_LIMIT"));

            assertThat(fixture.registry.get("heartlink.notification.stream.connections").gauge().value())
                    .isEqualTo(2);
            assertThat(fixture.registry.get("heartlink.notification.stream.connections.rejected")
                    .tag("limit", "user").counter().count()).isEqualTo(1);
            assertThat(fixture.registry.get("heartlink.notification.stream.connections.rejected")
                    .tag("limit", "global").counter().count()).isEqualTo(1);

            fixture.stream.shutdown();
            fixture.stream.shutdown();
            assertThat(fixture.registry.get("heartlink.notification.stream.connections").gauge().value())
                    .isZero();
        } finally {
            fixture.close();
        }
    }

    @Test
    void fullDispatchQueueClosesSlowConnectionAndRecordsRejection() throws Exception {
        var fixture = new Fixture(1, 1, 10, 2, true);
        try {
            RecordingEmitter emitter = (RecordingEmitter) fixture.stream.subscribe(11L, EXPIRY);
            assertThat(emitter.sendStarted.await(1, TimeUnit.SECONDS)).isTrue();
            fixture.stream.publish(11L, "event-1", "dummy.created", Map.of("id", 1));
            assertThat(fixture.executor.getQueue()).hasSize(1);

            fixture.stream.publish(11L, "event-2", "dummy.created", Map.of("id", 2));

            assertThat(fixture.registry.get("heartlink.notification.stream.dispatch.rejected")
                    .counter().count()).isEqualTo(1);
            assertThat(fixture.registry.get("heartlink.notification.stream.connections").gauge().value())
                    .isZero();
            assertThat(fixture.registry.get("heartlink.events").tag("event", "notification_delivery_failed")
                    .tag("outcome", "failure").counter().count()).isEqualTo(1);
        } finally {
            fixture.releaseBlockedSends();
            fixture.close();
        }
    }

    private static final class Fixture implements AutoCloseable {
        private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
        private final ThreadPoolExecutor executor;
        private final TestNotificationStream stream;
        private final boolean blockFirstSend;

        private Fixture(int workers, int queueCapacity, int maxConnections, int maxPerUser) {
            this(workers, queueCapacity, maxConnections, maxPerUser, false);
        }

        private Fixture(int workers, int queueCapacity, int maxConnections, int maxPerUser,
                        boolean blockFirstSend) {
            executor = new ThreadPoolExecutor(workers, workers, 0, TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(queueCapacity));
            this.blockFirstSend = blockFirstSend;
            var streamMetrics = new NotificationStreamMetrics(registry, executor);
            var properties = new NotificationStreamProperties();
            properties.setDispatcherThreads(workers);
            properties.setDispatchQueueCapacity(queueCapacity);
            properties.setMaximumConnections(maxConnections);
            properties.setMaximumConnectionsPerUser(maxPerUser);
            var dispatcher = new NotificationStreamDispatcher(executor, streamMetrics);
            MetricPort metrics = (event, outcome) -> Counter.builder("heartlink.events")
                    .tag("event", event.name().toLowerCase(java.util.Locale.ROOT))
                    .tag("outcome", outcome.name().toLowerCase(java.util.Locale.ROOT))
                    .register(registry).increment();
            stream = new TestNotificationStream(metrics, properties, streamMetrics, dispatcher, blockFirstSend);
        }

        private void releaseBlockedSends() {
            stream.emitters.forEach(emitter -> emitter.release.countDown());
        }

        @Override
        public void close() throws Exception {
            stream.shutdown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(1, TimeUnit.SECONDS)).isTrue();
            registry.close();
        }
    }

    private static final class TestNotificationStream extends NotificationStream {
        private final java.util.List<RecordingEmitter> emitters = new java.util.concurrent.CopyOnWriteArrayList<>();

        private TestNotificationStream(MetricPort metrics, NotificationStreamProperties properties,
                                       NotificationStreamMetrics streamMetrics,
                                       NotificationStreamDispatcher dispatcher, boolean blockFirstSend) {
            super(java.time.Clock.systemUTC(), metrics, properties, streamMetrics, dispatcher);
            this.blockFirstSend = blockFirstSend;
        }

        private final boolean blockFirstSend;

        @Override
        SseEmitter createEmitter(long timeout) {
            var emitter = new RecordingEmitter(timeout, blockFirstSend);
            emitters.add(emitter);
            return emitter;
        }
    }

    private static final class RecordingEmitter extends SseEmitter {
        private final AtomicInteger sendCount = new AtomicInteger();
        private final CountDownLatch sent = new CountDownLatch(1);
        private final CountDownLatch twoSends = new CountDownLatch(2);
        private final CountDownLatch sendStarted = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final boolean blockFirstSend;

        private RecordingEmitter(long timeout, boolean blockFirstSend) {
            super(timeout);
            this.blockFirstSend = blockFirstSend;
        }

        @Override
        public void send(SseEventBuilder builder) throws IOException {
            int count = sendCount.incrementAndGet();
            sent.countDown();
            twoSends.countDown();
            if (blockFirstSend && count == 1) {
                sendStarted.countDown();
                try {
                    release.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IOException(exception);
                }
            }
        }
    }
}
