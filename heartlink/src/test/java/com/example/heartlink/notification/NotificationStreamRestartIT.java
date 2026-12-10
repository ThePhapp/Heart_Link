package com.example.heartlink.notification;

import com.example.heartlink.HeartlinkApplication;
import com.example.heartlink.common.security.JwtService;
import com.example.heartlink.entity.User;
import com.example.heartlink.repository.UserRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.boot.web.server.context.WebServerApplicationContext;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationStreamRestartIT {
    @Test
    @Timeout(90)
    void applicationShutdownCleansLiveStreamAndRestartAcceptsNewConnection() throws Exception {
        ConfigurableApplicationContext first = startApplication();
        ConfigurableApplicationContext restarted = null;
        long firstUser = createUser(first);
        long restartedUser = 0;
        try (var http = HttpClient.newHttpClient(); var readers = Executors.newCachedThreadPool()) {
            var firstStream = first.getBean(NotificationStream.class);
            var firstMetrics = first.getBean(MeterRegistry.class);
            var firstResponse = subscribe(http, port(first), firstUser, first.getBean(JwtService.class).issue(firstUser));
            try (InputStream firstBody = firstResponse.body()) {
                assertThat(firstResponse.statusCode()).isEqualTo(200);
                var firstReader = new BufferedReader(new InputStreamReader(firstBody, StandardCharsets.UTF_8));
                assertThat(readFrame(readers, firstReader)).contains(":connected");

                first.close();
                first = null;
                assertThat(readToEnd(readers, firstReader).get(8, TimeUnit.SECONDS)).isTrue();
                awaitResourcesAtZero(firstMetrics, 0);
            }

            restarted = startApplication();
            restartedUser = createUser(restarted);
            var restartedStream = restarted.getBean(NotificationStream.class);
            var restartedMetrics = restarted.getBean(MeterRegistry.class);
            var restartedResponse = subscribe(http, port(restarted), restartedUser,
                    restarted.getBean(JwtService.class).issue(restartedUser));
            try (InputStream restartedBody = restartedResponse.body()) {
                assertThat(restartedResponse.statusCode()).isEqualTo(200);
                var restartedReader = new BufferedReader(new InputStreamReader(restartedBody, StandardCharsets.UTF_8));
                assertThat(readFrame(readers, restartedReader)).contains(":connected");

                // Remove the fixtures before closing the second app context; the active stream is independent.
                restarted.getBean(UserRepository.class).deleteAllById(List.of(firstUser, restartedUser));
                restarted.close();
                restarted = null;
                assertThat(readToEnd(readers, restartedReader).get(8, TimeUnit.SECONDS)).isTrue();
                awaitResourcesAtZero(restartedMetrics, 0);
            }
        } finally {
            if (restarted != null) {
                cleanupUsers(restarted, firstUser, restartedUser);
                restarted.close();
            }
            if (first != null) {
                cleanupUsers(first, firstUser);
                first.close();
            }
        }
    }

    private static ConfigurableApplicationContext startApplication() {
        return new SpringApplicationBuilder(HeartlinkApplication.class)
                .profiles("test")
                .properties(
                        "server.port=0",
                        "management.server.port=0",
                        "spring.datasource.hikari.maximum-pool-size=2",
                        "spring.datasource.hikari.minimum-idle=1",
                        "app.notifications.stream.maximum-connections=2",
                        "app.notifications.stream.maximum-per-user=2",
                        "app.notifications.stream.writer-threads=1",
                        "app.notifications.stream.pending-per-connection=1")
                .run();
    }

    private static int port(ConfigurableApplicationContext context) {
        return ((WebServerApplicationContext) context).getWebServer().getPort();
    }

    private static long createUser(ConfigurableApplicationContext context) {
        return context.getBean(UserRepository.class).saveAndFlush(User.builder()
                .email(UUID.randomUUID() + "@example.com")
                .name("SSE restart test")
                .passwordHash("unused")
                .build()).getId();
    }

    private static HttpResponse<InputStream> subscribe(HttpClient http, int port, long userId, String token)
            throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                        + "/api/v1/notifications/stream"))
                .header("Authorization", "Bearer " + token)
                .header("Accept", "text/event-stream")
                .timeout(Duration.ofSeconds(12)).GET().build();
        return http.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream()).get(8, TimeUnit.SECONDS);
    }

    private static String readFrame(ExecutorService readers, BufferedReader reader) throws Exception {
        return readers.submit(() -> {
            var frame = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty()) {
                    if (!frame.isEmpty() && !frame.toString().contains(":heartbeat")) {
                        return frame.toString();
                    }
                    frame.setLength(0);
                } else {
                    frame.append(line).append('\n');
                }
            }
            return frame.toString();
        }).get(6, TimeUnit.SECONDS);
    }

    private static java.util.concurrent.Future<Boolean> readToEnd(ExecutorService readers, BufferedReader reader) {
        return readers.submit(() -> {
            while (reader.readLine() != null) { }
            return true;
        });
    }

    private static void awaitResourcesAtZero(MeterRegistry meters, int expectedThreads) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (System.nanoTime() < deadline
                && (gauge(meters, "heartlink.sse.connections") != 0
                || gauge(meters, "heartlink.sse.dispatch.active") != 0
                || gauge(meters, "heartlink.sse.dispatch.queued") != 0
                || gauge(meters, "heartlink.sse.dispatch.threads") != expectedThreads)) {
            Thread.sleep(20);
        }
        assertThat(gauge(meters, "heartlink.sse.connections")).isZero();
        assertThat(gauge(meters, "heartlink.sse.dispatch.active")).isZero();
        assertThat(gauge(meters, "heartlink.sse.dispatch.queued")).isZero();
        assertThat(gauge(meters, "heartlink.sse.dispatch.threads")).isEqualTo(expectedThreads);
    }

    private static double gauge(MeterRegistry meters, String name) {
        return meters.get(name).gauge().value();
    }

    private static void cleanupUsers(ConfigurableApplicationContext context, long... ids) {
        if (ids.length == 0 || java.util.Arrays.stream(ids).allMatch(id -> id == 0)) {
            return;
        }
        var filtered = java.util.Arrays.stream(ids).filter(id -> id != 0).boxed().toList();
        var marks = String.join(",", java.util.Collections.nCopies(filtered.size(), "?"));
        context.getBean(JdbcTemplate.class).update("delete from notifications where user_id in (" + marks + ")",
                filtered.toArray());
        context.getBean(UserRepository.class).deleteAllById(filtered);
    }
}
