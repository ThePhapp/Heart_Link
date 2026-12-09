package com.example.heartlink.notification;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicInteger;

/** Fixed-cardinality stream gauges and rejection counters. */
public class NotificationStreamMetrics {
    private final AtomicInteger connections = new AtomicInteger();
    private final Counter perUserConnectionRejections;
    private final Counter globalConnectionRejections;
    private final Counter dispatchRejections;

    public NotificationStreamMetrics(MeterRegistry registry, ThreadPoolExecutor dispatcher) {
        Gauge.builder("heartlink.notification.stream.connections", connections, AtomicInteger::get)
                .description("Open notification stream connections in this application process")
                .register(registry);
        Gauge.builder("heartlink.notification.stream.dispatch.queue", dispatcher,
                        executor -> executor.getQueue().size())
                .description("Queued notification stream deliveries")
                .register(registry);
        Gauge.builder("heartlink.notification.stream.dispatch.active", dispatcher,
                        ThreadPoolExecutor::getActiveCount)
                .description("Active notification stream delivery workers")
                .register(registry);
        perUserConnectionRejections = Counter.builder("heartlink.notification.stream.connections.rejected")
                .tag("limit", "user").register(registry);
        globalConnectionRejections = Counter.builder("heartlink.notification.stream.connections.rejected")
                .tag("limit", "global").register(registry);
        dispatchRejections = Counter.builder("heartlink.notification.stream.dispatch.rejected")
                .register(registry);
    }

    void connectionOpened() { connections.incrementAndGet(); }
    void connectionClosed() { connections.updateAndGet(current -> Math.max(0, current - 1)); }
    void rejectUserConnection() { perUserConnectionRejections.increment(); }
    void rejectGlobalConnection() { globalConnectionRejections.increment(); }
    void rejectDispatch() { dispatchRejections.increment(); }
    int connectionCount() { return connections.get(); }
}
