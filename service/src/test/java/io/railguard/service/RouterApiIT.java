package io.railguard.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.railguard.core.outcome.Outcome;
import io.railguard.core.status.StatusCheckResult;
import io.railguard.core.time.Clock;
import io.railguard.service.engine.RouterEngine;
import io.railguard.service.engine.Waker;
import io.railguard.service.status.PspStatusClient;
import io.railguard.service.support.EngineHarness;
import io.railguard.service.support.Http;
import io.railguard.service.support.ManualClock;
import io.railguard.service.support.QueuedExecutor;
import io.railguard.service.support.StubPspStatus;
import java.util.List;
import java.util.concurrent.Executor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The v1 API end to end against Postgres 16, with a manual clock, status-API answers released by the
 * test, and a stub PSP status API.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"railguard.resolver.checks-per-intent=1", "railguard.seed=11"})
@Testcontainers
class RouterApiIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

    static final ManualClock CLOCK = new ManualClock(EngineHarness.T0);
    static final QueuedExecutor ANSWERS = new QueuedExecutor();
    static final StubPspStatus PSP = new StubPspStatus();

    @TestBean(name = "clock", methodName = "manualClock")
    Clock clock;

    @TestBean(name = "waker", methodName = "noWaker")
    Waker waker;

    @TestBean(name = "statusCheckExecutor", methodName = "queuedAnswers")
    Executor statusCheckExecutor;

    @TestBean(name = "pspStatusClient", methodName = "stubPsp")
    PspStatusClient pspStatusClient;

    static Clock manualClock() {
        return CLOCK;
    }

    static Waker noWaker() {
        return (t, wake) -> { };
    }

    static Executor queuedAnswers() {
        return ANSWERS;
    }

    static PspStatusClient stubPsp() {
        return PSP;
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    RouterEngine engine;

    Http http;

    @BeforeEach
    void client() {
        http = new Http(port);
    }

    @Test
    void routeRespondResolveByWebhookAndShowThePayment() {
        Http.Response route = http.route(1, "UPI_INTENT", 30_000, "bank-a");
        assertThat(route.status()).isEqualTo(200);
        String key = route.read("$.attemptKey");
        String psp = route.read("$.psp");
        double propensity = route.number("$.propensity");
        assertThat(key).isEqualTo("1-1");
        assertThat(propensity).isGreaterThan(0).isLessThanOrEqualTo(1);
        assertThat(route.<List<?>>read("$.candidates")).hasSize(4);

        Http.Response pending = http.outcome(key, "PENDING", null);
        assertThat(pending.status()).isEqualTo(200);
        assertThat(pending.<String>read("$.next")).isEqualTo("AWAIT_RESOLUTION");

        assertThat(http.webhook(psp, "evt-1", key, "SUCCESS").<Boolean>read("$.applied")).isTrue();
        assertThat(http.webhook(psp, "evt-1", key, "SUCCESS").<Boolean>read("$.duplicate")).isTrue();

        Http.Response payment = http.get("/v1/payments/1");
        assertThat(payment.<String>read("$.state")).isEqualTo("SUCCEEDED");
        assertThat(payment.<String>read("$.attempts[0].response.kind")).isEqualTo("PENDING");
        assertThat(payment.<String>read("$.attempts[0].finalOutcome.kind")).isEqualTo("SUCCESS");
        assertThat(payment.<String>read("$.attempts[0].finalSource")).isEqualTo("WEBHOOK");
        assertThat(payment.number("$.attempts[0].decision.propensity")).isEqualTo(propensity);
        assertThat(jdbc.sql("SELECT propensity FROM decisions d JOIN attempts a USING (attempt_id) "
                + "WHERE a.attempt_key = '1-1'").query(Double.class).single()).isEqualTo(propensity);
    }

    @Test
    void cascadesOnlyAfterATechnicalDecline() {
        String first = http.route(2, "CARD", 150_000, "bank-b").read("$.attemptKey");
        Http.Response declined = http.outcome(first, "TECHNICAL_DECLINE", "CARD_96");
        assertThat(declined.<String>read("$.next")).isEqualTo("CASCADE");
        Http.Response second = http.route(2, "CARD", 150_000, "bank-b");
        assertThat(second.<String>read("$.attemptKey")).isEqualTo("2-2");
        assertThat(http.outcome("2-2", "BUSINESS_DECLINE", "CARD_51").<String>read("$.intentState"))
                .isEqualTo("FAILED_DEFINITE");
        assertProblem(http.route(2, "CARD", 150_000, "bank-b"), 409);
    }

    @Test
    void errorsAreProblemJson() {
        assertProblem(http.route(3, "UPI_INTENT", 30_000, "bank-z"), 400);
        assertProblem(http.route(3, "UPI_INTENT", -5, "bank-a"), 400);
        assertProblem(http.get("/v1/payments/987654"), 404);
        assertProblem(http.outcome("987654-1", "SUCCESS", null), 404);
        String key = http.route(3, "UPI_INTENT", 30_000, "bank-a").read("$.attemptKey");
        assertProblem(http.outcome(key, "TECHNICAL_DECLINE", "NOPE"), 400);
        http.outcome(key, "PENDING", null);
        assertProblem(http.route(3, "UPI_INTENT", 30_000, "bank-a"), 409);
    }

    @Test
    void theAllocatorChecksThroughTheGateAndLearnsTheAnswer() {
        String key = http.route(4, "UPI_COLLECT", 50_000, "bank-c").read("$.attemptKey");
        http.outcome(key, "TIMEOUT", null);
        PSP.answer(key, new StatusCheckResult.Resolved(Outcome.SUCCESS));
        Http.Response queue = http.get("/v1/checks/queue");
        assertThat(queue.<List<String>>read("$[?(@.attemptKey == '" + key + "')].gate")).containsExactly("DEFERRED");

        CLOCK.advance(91_000);
        engine.runDue();
        ANSWERS.runAll();

        Http.Response payment = http.get("/v1/payments/4");
        assertThat(payment.<String>read("$.state")).isEqualTo("SUCCEEDED");
        assertThat(payment.<String>read("$.attempts[0].finalSource")).isEqualTo("STATUS_CHECK");
        assertThat(payment.<String>read("$.attempts[0].statusChecks[0].result")).isEqualTo("SUCCESS");
        assertThat(PSP.calls()).anySatisfy(c -> assertThat(c.attemptKey()).isEqualTo(key));
    }

    @Test
    void healthAndMetricsAreExposed() {
        http.route(5, "NETBANKING", 250_000, "bank-d");
        Http.Response health = http.get("/v1/health/psps");
        assertThat(health.<List<String>>read("$[*].psp")).containsExactly("psp-a", "psp-b", "psp-c", "psp-d");
        assertThat(health.<List<String>>read("$[0].banks[*].state")).hasSize(8).containsOnly("HEALTHY");

        String metrics = http.get("/actuator/prometheus").body();
        assertThat(metrics).contains("railguard_decisions_total{", "railguard_psp_health{bank=\"all\",psp=\"psp-a\"}",
                "railguard_checks_open ", "railguard_gate_refusals_total{rule=\"TOKEN_BUCKET\"}",
                "http_server_requests_seconds_bucket");
    }

    private static void assertProblem(Http.Response r, int status) {
        assertThat(r.status()).isEqualTo(status);
        assertThat(r.contentType()).startsWith("application/problem+json");
        assertThat(r.<Integer>read("$.status")).isEqualTo(status);
    }
}
