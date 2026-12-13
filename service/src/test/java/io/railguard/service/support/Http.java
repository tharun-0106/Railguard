package io.railguard.service.support;

import com.jayway.jsonpath.JsonPath;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

/** A small JSON client for integration tests. */
public final class Http {

    /** A response: status, content type and body, with JSONPath reads. */
    public record Response(int status, String contentType, String body) {
        public <T> T read(String path) {
            return JsonPath.read(body, path);
        }

        public double number(String path) {
            return ((Number) JsonPath.read(body, path)).doubleValue();
        }
    }

    private final HttpClient client = HttpClient.newHttpClient();
    private final String base;

    public Http(int port) {
        this.base = "http://localhost:" + port;
    }

    public Response get(String path) {
        return send(HttpRequest.newBuilder(URI.create(base + path)).GET().build());
    }

    public Response post(String path, String json) {
        return send(HttpRequest.newBuilder(URI.create(base + path)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build());
    }

    public Response route(long intentId, String method, long amountPaise, String bank) {
        return post("/v1/route", "{\"intentId\":%d,\"method\":\"%s\",\"amountPaise\":%d,\"bank\":\"%s\"}"
                .formatted(intentId, method, amountPaise, bank));
    }

    public Response outcome(String attemptKey, String outcome, String declineCode) {
        return post("/v1/outcomes", "{\"attemptKey\":\"%s\",\"outcome\":\"%s\",%s\"latencyMs\":800}"
                .formatted(attemptKey, outcome, declineCode == null ? "" : "\"declineCode\":\"" + declineCode + "\","));
    }

    public Response webhook(String psp, String eventId, String attemptKey, String outcome) {
        return post("/v1/webhooks/" + psp, "{\"eventId\":\"%s\",\"attemptKey\":\"%s\",\"outcome\":\"%s\"}"
                .formatted(eventId, attemptKey, outcome));
    }

    private Response send(HttpRequest request) {
        try {
            HttpResponse<String> r = client.send(request, HttpResponse.BodyHandlers.ofString());
            return new Response(r.statusCode(), r.headers().firstValue("Content-Type").orElse(""), r.body());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
