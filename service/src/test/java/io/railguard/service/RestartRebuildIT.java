package io.railguard.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.railguard.core.time.Clock;
import io.railguard.service.engine.RouterEngine;
import io.railguard.service.engine.Waker;
import io.railguard.service.status.PspStatusClient;
import io.railguard.service.support.EngineHarness;
import io.railguard.service.support.Http;
import io.railguard.service.support.ManualClock;
import io.railguard.service.support.QueuedExecutor;
import io.railguard.service.support.StubPspStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * "Restart rebuilds state" (DESIGN §12): run traffic through the whole service, stop it, start a new one
 * on the same database, and require the same router state (posteriors, health, gate windows, open
 * attempts with their check history, cascades, check credit) and the same behaviour.
 */
@Testcontainers
class RestartRebuildIT {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

    static final ManualClock CLOCK = new ManualClock(EngineHarness.T0);
    static final QueuedExecutor ANSWERS = new QueuedExecutor();
    static final StubPspStatus PSP = new StubPspStatus();

    /** Test doubles for time and the PSPs, registered after (and over) the service's own beans. */
    static class Doubles {
        @Bean
        Clock clock() {
            return CLOCK;
        }

        @Bean
        Waker waker() {
            return (t, wake) -> { };
        }

        @Bean
        Executor statusCheckExecutor() {
            return ANSWERS;
        }

        @Bean
        PspStatusClient pspStatusClient() {
            return PSP;
        }
    }

    static ConfigurableApplicationContext start() {
        // command-line arguments: they outrank application.yml (builder default properties do not)
        return new SpringApplicationBuilder(RailguardApplication.class, Doubles.class)
                .run("--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "--spring.datasource.username=" + POSTGRES.getUsername(),
                        "--spring.datasource.password=" + POSTGRES.getPassword(),
                        "--spring.main.allow-bean-definition-overriding=true", "--server.port=0",
                        "--railguard.seed=7", "--railguard.resolver.checks-per-intent=1");
    }

    static Http http(ConfigurableApplicationContext ctx) {
        return new Http(((WebServerApplicationContext) ctx).getWebServer().getPort());
    }

    @Test
    void restartRebuildsTheRoutersState() {
        long firstFailing;
        long terminal;
        long cascading;
        String earlyWebhook;
        List<String> pending = new ArrayList<>();
        RouterEngine.Snapshot before;
        try (ConfigurableApplicationContext ctx = start()) {
            Http http = http(ctx);
            RouterEngine engine = ctx.getBean(RouterEngine.class);
            long id = 1;
            for (int i = 0; i < 300; i++) { // a healthy history, then an outage of bank-h
                http.outcome(http.route(id++, "UPI_INTENT", 30_000, "bank-h").read("$.attemptKey"), "SUCCESS", null);
                CLOCK.advance(100);
            }
            firstFailing = id;
            for (int i = 0; i < 60; i++) {
                long intent = id++;
                http.outcome(http.route(intent, "UPI_INTENT", 30_000, "bank-h").read("$.attemptKey"),
                        "TECHNICAL_DECLINE", "XY");
                http.outcome(http.route(intent, "UPI_INTENT", 30_000, "bank-h").read("$.attemptKey"),
                        "TECHNICAL_DECLINE", "XY");
                CLOCK.advance(200);
            }
            terminal = firstFailing;
            for (int i = 0; i < 6; i++) {
                String key = http.route(id++, i < 3 ? "UPI_COLLECT" : "CARD", 80_000, "bank-a").read("$.attemptKey");
                http.outcome(key, i % 2 == 0 ? "PENDING" : "TIMEOUT", null);
                pending.add(key);
            }
            for (int s = 0; s < 95; s++) { // every second: the allocator ticks, checks go out, answers come back
                CLOCK.advance(1_000);
                engine.runDue();
                ANSWERS.runAll();
            }
            cascading = id++;
            http.outcome(http.route(cascading, "UPI_INTENT", 30_000, "bank-c").read("$.attemptKey"),
                    "TECHNICAL_DECLINE", "XY");
            Http.Response inFlight = http.route(id++, "UPI_INTENT", 30_000, "bank-c");
            earlyWebhook = inFlight.read("$.attemptKey");
            http.webhook(inFlight.read("$.psp"), "early-1", earlyWebhook, "SUCCESS");

            CLOCK.set(Math.floorDiv(CLOCK.nowMillis(), 5_000) * 5_000 + 5_000);
            before = engine.snapshot();
        }
        assertThat(before.health().values()).as("an outage was detected").containsAnyOf("DEGRADED", "DOWN");
        assertThat(before.openAttempts()).hasSize(7);
        assertThat(before.openAttempts().values()).filteredOn(v -> v.contains("sent=3")).hasSize(6);
        assertThat(before.intents().get(cascading)).startsWith("CASCADING");

        try (ConfigurableApplicationContext ctx = start()) {
            Http http = http(ctx);
            RouterEngine engine = ctx.getBean(RouterEngine.class);

            RouterEngine.Snapshot after = engine.snapshot();
            assertThat(after).usingRecursiveComparison().isEqualTo(before);

            // the same behaviour: ended intents stay ended, cascades resume, early webhooks apply ...
            assertThat(http.route(terminal, "UPI_INTENT", 30_000, "bank-h").status()).isEqualTo(409);
            assertThat(http.route(cascading, "UPI_INTENT", 30_000, "bank-c").<Integer>read("$.attemptNumber"))
                    .isEqualTo(2);
            assertThat(http.outcome(earlyWebhook, "PENDING", null).<String>read("$.intentState"))
                    .isEqualTo("SUCCEEDED");
            // ... and the per-attempt cap holds across the restart: no fourth check within 2 h
            int sentBefore = PSP.calls().size();
            for (int s = 0; s < 60; s++) {
                CLOCK.advance(1_000);
                engine.runDue();
                ANSWERS.runAll();
            }
            assertThat(PSP.calls()).hasSize(sentBefore);
            JdbcClient jdbc = ctx.getBean(JdbcClient.class);
            for (String key : pending) {
                assertThat(jdbc.sql("SELECT count(*) FROM status_checks c JOIN attempts a USING (attempt_id) "
                        + "WHERE a.attempt_key = ?").param(key).query(Long.class).single()).isEqualTo(3);
            }
            assertThat(http.get("/v1/checks/queue").<List<String>>read("$[*].deferredBy[*]"))
                    .contains("PER_ATTEMPT_CAP");
        }
    }
}
