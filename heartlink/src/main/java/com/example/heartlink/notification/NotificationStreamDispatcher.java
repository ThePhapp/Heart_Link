package com.example.heartlink.notification;

import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;

/** Bounded, non-blocking dispatch boundary for potentially slow SSE writes. */
@Component
public class NotificationStreamDispatcher {
    private final ThreadPoolExecutor executor;
    private final NotificationStreamMetrics metrics;

    public NotificationStreamDispatcher(ThreadPoolExecutor notificationStreamExecutor,
                                        NotificationStreamMetrics metrics) {
        this.executor = notificationStreamExecutor;
        this.metrics = metrics;
    }

    public boolean dispatch(Runnable delivery) {
        try {
            executor.execute(delivery);
            return true;
        } catch (RejectedExecutionException exception) {
            metrics.rejectDispatch();
            return false;
        }
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdown();
    }
}
