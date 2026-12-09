package com.example.heartlink.notification;

import com.example.heartlink.common.error.ApiException;
import com.example.heartlink.common.observability.MetricPort;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/** Phase 1 broadcaster: live subscriptions belong to this application instance. */
@Component
@EnableScheduling
public class NotificationStream implements UserEventPort {
    private static final Logger log = LoggerFactory.getLogger(NotificationStream.class);
    private final ConcurrentHashMap<Long, Set<Connection>> connections = new ConcurrentHashMap<>();
    private final Clock clock;
    private final MetricPort metrics;
    private final NotificationStreamProperties properties;
    private final NotificationStreamMetrics streamMetrics;
    private final NotificationStreamDispatcher dispatcher;

    public NotificationStream(Clock clock, MetricPort metrics, NotificationStreamProperties properties,
                              NotificationStreamMetrics streamMetrics, NotificationStreamDispatcher dispatcher) {
        if (properties.getMaximumConnections() < 1 || properties.getMaximumConnectionsPerUser() < 1) {
            throw new IllegalArgumentException("Notification stream connection limits must be positive");
        }
        this.clock = clock;
        this.metrics = metrics;
        this.properties = properties;
        this.streamMetrics = streamMetrics;
        this.dispatcher = dispatcher;
    }

    public SseEmitter subscribe(Long userId, Instant expiresAt) {
        long timeout = Duration.between(clock.instant(), expiresAt).toMillis();
        if (timeout <= 0) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Access token has expired");
        }
        var emitter = createEmitter(timeout);
        var connection = new Connection(userId, expiresAt, emitter);
        emitter.onCompletion(() -> {
            connection.closed.set(true);
            remove(connection);
        });
        emitter.onTimeout(() -> close(connection));
        emitter.onError(error -> close(connection));
        ConnectionLimit rejection = add(connection);
        if (rejection != null) {
            emitter.complete();
            if (rejection == ConnectionLimit.PER_USER) {
                streamMetrics.rejectUserConnection();
            } else {
                streamMetrics.rejectGlobalConnection();
            }
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "STREAM_CONNECTION_LIMIT",
                    "Notification stream connection capacity is full");
        }
        enqueue(connection, SseEmitter.event().comment("connected").reconnectTime(3000), false);
        return emitter;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onNotificationsCreated(NotificationsCreated event) {
        for (var delivery : event.deliveries()) {
            var notification = delivery.notification();
            publish(delivery.userId(), notification.id().toString(), "match.created",
                    new MatchEvent(notification.id(), notification.matchId()));
        }
    }

    @Override
    public void publish(Long userId, String eventId, String eventName, Object data) {
        Set<Connection> clients = connections.get(userId);
        if (clients == null || clients.isEmpty()) {
            return;
        }
        for (Connection connection : new ArrayList<>(clients)) {
            enqueue(connection, SseEmitter.event().id(eventId).name(eventName).data(data), true);
        }
    }

    @Scheduled(fixedDelay = 15000)
    public void heartbeat() {
        connections.values().forEach(clients -> clients.forEach(connection ->
                enqueue(connection, SseEmitter.event().comment("heartbeat"), false)));
    }

    private void enqueue(Connection connection, SseEmitter.SseEventBuilder event, boolean notification) {
        if (connection.closed.get()) {
            return;
        }
        boolean accepted = dispatcher.dispatch(() -> send(connection, event, notification));
        if (!accepted) {
            if (notification) {
                deliveryFailed();
            }
            // A full queue identifies a slow consumer; disconnect it and let REST history recover missed hints.
            close(connection);
        }
    }

    private void send(Connection connection, SseEmitter.SseEventBuilder event, boolean notification) {
        if (connection.closed.get()) {
            return;
        }
        if (!clock.instant().isBefore(connection.expiresAt())) {
            close(connection);
            if (notification) {
                deliveryFailed();
            }
            return;
        }
        try {
            connection.emitter().send(event);
            if (notification) {
                metrics.increment(MetricPort.Event.NOTIFICATION_DELIVERED, MetricPort.Outcome.SUCCESS);
            }
        } catch (IOException | IllegalStateException exception) {
            log.debug("Closing notification stream for user {}", connection.userId(), exception);
            close(connection);
            if (notification) {
                deliveryFailed();
            }
        } catch (RuntimeException exception) {
            log.warn("Notification delivery failed for user {}; history remains available",
                    connection.userId(), exception);
            close(connection);
            if (notification) {
                deliveryFailed();
            }
        }
    }

    private void deliveryFailed() {
        metrics.increment(MetricPort.Event.NOTIFICATION_DELIVERY_FAILED, MetricPort.Outcome.FAILURE);
    }

    SseEmitter createEmitter(long timeout) {
        return new SseEmitter(timeout);
    }

    private synchronized ConnectionLimit add(Connection connection) {
        Set<Connection> clients = connections.get(connection.userId());
        if (clients != null && clients.size() >= properties.getMaximumConnectionsPerUser()) {
            return ConnectionLimit.PER_USER;
        }
        if (streamMetrics.connectionCount() >= properties.getMaximumConnections()) {
            return ConnectionLimit.GLOBAL;
        }
        if (clients == null) {
            clients = ConcurrentHashMap.newKeySet();
            connections.put(connection.userId(), clients);
        }
        clients.add(connection);
        connection.registered.set(true);
        streamMetrics.connectionOpened();
        return null;
    }

    private synchronized void remove(Connection connection) {
        if (!connection.registered.compareAndSet(true, false)) {
            return;
        }
        Set<Connection> clients = connections.get(connection.userId());
        if (clients != null && clients.remove(connection)) {
            streamMetrics.connectionClosed();
            if (clients.isEmpty()) {
                connections.remove(connection.userId(), clients);
            }
        }
    }

    private void close(Connection connection) {
        if (connection.closed.compareAndSet(false, true)) {
            remove(connection);
            connection.emitter().complete();
        }
    }

    @PreDestroy
    public void shutdown() {
        connections.values().forEach(clients -> clients.forEach(this::close));
    }

    /** Close async requests before the web server begins its graceful-shutdown wait. */
    @EventListener(ContextClosedEvent.class)
    public void onContextClosed() {
        shutdown();
    }

    enum ConnectionLimit { PER_USER, GLOBAL }

    private static final class Connection {
        private final Long userId;
        private final Instant expiresAt;
        private final SseEmitter emitter;
        private final AtomicBoolean registered = new AtomicBoolean();
        private final AtomicBoolean closed = new AtomicBoolean();

        private Connection(Long userId, Instant expiresAt, SseEmitter emitter) {
            this.userId = userId;
            this.expiresAt = expiresAt;
            this.emitter = emitter;
        }

        private Long userId() { return userId; }
        private Instant expiresAt() { return expiresAt; }
        private SseEmitter emitter() { return emitter; }
    }

    private record MatchEvent(@JsonProperty("notification_id") Long notificationId,
                              @JsonProperty("match_id") Long matchId) { }
}
