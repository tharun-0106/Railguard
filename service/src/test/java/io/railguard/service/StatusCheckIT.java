package io.railguard.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.sun.net.httpserver.HttpServer;
import io.railguard.service.status.HttpPspStatusClient;
import io.railguard.service.status.PspStatusClient;
import io.railguard.service.support.Http;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The allocator as a scheduled task (DESIGN §12) with nothing faked but the PSP: the system clock, the
 * virtual-thread waker and executor, and HTTP to a stub status API. The NPCI minimum delay is cut to
 * 1 s so the test runs in seconds.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"railguard.limits.min-delay=1s", "railguard.resolver.checks-per-intent=1"})
@Testcontainers
class StatusCheckIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

    static final HttpServer PSP_SERVER = statusServer();
    static final List<String> REQUESTED = new CopyOnWriteArrayList<>();
    static final List<Boolean> ON_VIRTUAL_THREAD = new CopyOnWriteArrayList<>();

    @TestBean(name = "pspStatusClient", methodName = "recordingHttpClient")
    PspStatusClient pspStatusClient;

    /** The real HTTP client, noting which thread calls it. */
    static PspStatusClient recordingHttpClient() {
        URI base = URI.create("http://localhost:" + PSP_SERVER.getAddress().getPort() + "/status");
        HttpPspStatusClient http = new HttpPspStatusClient(Map.of("psp-a", base, "psp-b", base, "psp-c", base,
                "psp-d", base), Duration.ofSeconds(2));
        return (psp, key) -> {
            ON_VIRTUAL_THREAD.add(Thread.currentThread().isVirtual());
            return http.check(psp, key);
        };
    }

    static HttpServer statusServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/status/", exchange -> {
                REQUESTED.add(exchange.getRequestURI().getPath());
                byte[] body = "{\"status\":\"SUCCESS\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void stopServer() {
        PSP_SERVER.stop(0);
    }

    @LocalServerPort
    int port;

    @Test
    void aPendingPaymentIsCheckedOnSchedulePastTheMinimumDelayAndResolved() {
        Http http = new Http(port);
        for (long id = 1; id <= 3; id++) { // credit for a few checks
            http.outcome(http.route(id, "UPI_INTENT", 30_000, "bank-a").read("$.attemptKey"), "SUCCESS", null);
        }
        Http.Response route = http.route(10, "UPI_INTENT", 30_000, "bank-a");
        String key = route.read("$.attemptKey");
        http.outcome(key, "PENDING", null);

        await().atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(200))
                .until(() -> "SUCCEEDED".equals(http.get("/v1/payments/10").read("$.state")));

        Http.Response payment = http.get("/v1/payments/10");
        assertThat(payment.<String>read("$.attempts[0].finalSource")).isEqualTo("STATUS_CHECK");
        assertThat(payment.<String>read("$.attempts[0].statusChecks[0].result")).isEqualTo("SUCCESS");
        assertThat(REQUESTED).contains("/status/" + key);
        assertThat(ON_VIRTUAL_THREAD).isNotEmpty().containsOnly(true);
    }
}
