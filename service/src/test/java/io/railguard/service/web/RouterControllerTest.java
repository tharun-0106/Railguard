package io.railguard.service.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import io.railguard.core.routing.Decision;
import io.railguard.service.engine.ConflictException;
import io.railguard.service.engine.InvalidRequestException;
import io.railguard.service.engine.NotFoundException;
import io.railguard.service.engine.RouterEngine;
import io.railguard.service.store.RouterStore;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** The v1 API's request validation and its problem+json errors, with the router mocked. */
@WebMvcTest(RouterController.class)
class RouterControllerTest {

    @Autowired
    MockMvcTester mvc;

    @MockitoBean
    RouterEngine engine;

    @MockitoBean
    RouterStore store;

    @Test
    void routeReturnsTheDecisionWithItsPropensity() {
        Decision d = new Decision("ts-pa", List.of(new Decision.Candidate("psp-a", 0.97),
                new Decision.Candidate("psp-b", 0.95)), "psp-a", 0.81, "argmax");
        when(engine.route(any())).thenReturn(new RouterEngine.RouteResult(1, 1, "1-1", d));

        MvcTestResult result = post("/v1/route",
                "{\"intentId\":1,\"method\":\"UPI_INTENT\",\"amountPaise\":30000,\"bank\":\"bank-a\"}");

        assertThat(result).hasStatus(HttpStatus.OK).bodyJson().extractingPath("$.propensity").isEqualTo(0.81);
        assertThat(result).bodyJson().extractingPath("$.attemptKey").isEqualTo("1-1");
        assertThat(result).bodyJson().extractingPath("$.candidates[1].psp").isEqualTo("psp-b");
    }

    @Test
    void invalidBodiesAreProblems() {
        assertProblem(post("/v1/route", "{\"intentId\":0,\"method\":\"UPI_INTENT\",\"amountPaise\":30000,"
                + "\"bank\":\"bank-a\"}"), HttpStatus.BAD_REQUEST);
        assertProblem(post("/v1/route", "{\"intentId\":1,\"method\":\"CHEQUE\",\"amountPaise\":30000,"
                + "\"bank\":\"bank-a\"}"), HttpStatus.BAD_REQUEST);
        assertProblem(post("/v1/route", "{\"intentId\":1}"), HttpStatus.BAD_REQUEST);
        assertProblem(post("/v1/route", "not json"), HttpStatus.BAD_REQUEST);
        assertProblem(post("/v1/outcomes", "{\"attemptKey\":\"1-1\",\"outcome\":\"SUCCESS\",\"latencyMs\":-1}"),
                HttpStatus.BAD_REQUEST);
        assertProblem(post("/v1/webhooks/psp-a", "{\"attemptKey\":\"1-1\",\"outcome\":\"SUCCESS\"}"),
                HttpStatus.BAD_REQUEST);
    }

    @Test
    void routerRefusalsAreProblems() {
        String route = "{\"intentId\":1,\"method\":\"UPI_INTENT\",\"amountPaise\":30000,\"bank\":\"bank-a\"}";
        when(engine.route(any())).thenThrow(new ConflictException("intent 1 is INDETERMINATE"));
        MvcTestResult conflict = post("/v1/route", route);
        assertProblem(conflict, HttpStatus.CONFLICT);
        assertThat(conflict).bodyJson().extractingPath("$.detail").isEqualTo("intent 1 is INDETERMINATE");

        when(engine.respond(any())).thenThrow(new InvalidRequestException("unknown decline code Q1"));
        assertProblem(post("/v1/outcomes", "{\"attemptKey\":\"1-1\",\"outcome\":\"TECHNICAL_DECLINE\","
                + "\"declineCode\":\"Q1\",\"latencyMs\":10}"), HttpStatus.BAD_REQUEST);

        when(engine.webhook(any())).thenThrow(new NotFoundException("unknown PSP psp-z"));
        assertProblem(post("/v1/webhooks/psp-z", "{\"eventId\":\"e\",\"attemptKey\":\"1-1\",\"outcome\":\"SUCCESS\"}"),
                HttpStatus.NOT_FOUND);

        when(store.intent(42)).thenReturn(Optional.empty());
        assertProblem(mvc.get().uri("/v1/payments/42").exchange(), HttpStatus.NOT_FOUND);
    }

    private MvcTestResult post(String uri, String body) {
        return mvc.post().uri(uri).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private static void assertProblem(MvcTestResult result, HttpStatus status) {
        assertThat(result).hasStatus(status).hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo(status.value());
    }
}
