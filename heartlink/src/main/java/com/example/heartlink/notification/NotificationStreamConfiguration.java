package com.example.heartlink.notification;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(NotificationStreamProperties.class)
public class NotificationStreamConfiguration {
    @Bean(destroyMethod = "shutdownNow")
    ThreadPoolExecutor notificationStreamExecutor(NotificationStreamProperties properties) {
        requirePositive(properties.getDispatcherThreads(), "dispatcher-threads");
        requirePositive(properties.getDispatchQueueCapacity(), "dispatch-queue-capacity");
        AtomicInteger threadNumber = new AtomicInteger();
        ThreadFactory threadFactory = task -> {
            Thread thread = new Thread(task, "heartlink-sse-dispatch-" + threadNumber.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
        int threads = properties.getDispatcherThreads();
        return new ThreadPoolExecutor(threads, threads, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(properties.getDispatchQueueCapacity()), threadFactory,
                new ThreadPoolExecutor.AbortPolicy());
    }

    @Bean
    NotificationStreamMetrics notificationStreamMetrics(MeterRegistry registry,
                                                        ThreadPoolExecutor notificationStreamExecutor) {
        return new NotificationStreamMetrics(registry, notificationStreamExecutor);
    }

    private static void requirePositive(int value, String name) {
        if (value < 1) {
            throw new IllegalArgumentException("Notification stream " + name + " must be positive");
        }
    }
}
