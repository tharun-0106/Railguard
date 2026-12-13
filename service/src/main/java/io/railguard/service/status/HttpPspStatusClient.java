package io.railguard.service.status;

import io.railguard.core.outcome.DeclineCode;
import io.railguard.core.outcome.DeclineCodes;
import io.railguard.core.outcome.Outcome;
import io.railguard.core.status.StatusCheckResult;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Calls {@code GET {statusUrl}/{attemptKey}} on the PSP, which answers
 * {@code {"status": "SUCCESS" | "BUSINESS_DECLINE" | "TECHNICAL_DECLINE" | "PENDING", "declineCode": …}}.
 * A PSP without a status URL, an error, a timeout or an answer it cannot read is
 * {@link StatusCheckResult#UNAVAILABLE}.
 */
public final class HttpPspStatusClient implements PspStatusClient {

    /** The PSP's answer. */
    record Answer(String status, String declineCode) {}

    private static final Logger log = LoggerFactory.getLogger(HttpPspStatusClient.class);

    private final Map<String, URI> statusUrls; // lookup only
    private final RestClient http;

    public HttpPspStatusClient(Map<String, URI> statusUrls, Duration timeout) {
        this.statusUrls = new HashMap<>(statusUrls);
        HttpClient client = HttpClient.newBuilder().connectTimeout(timeout).build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(timeout);
        this.http = RestClient.builder().requestFactory(factory).build();
    }

    @Override
    public StatusCheckResult check(String psp, String attemptKey) {
        URI base = statusUrls.get(psp);
        if (base == null) {
            return StatusCheckResult.UNAVAILABLE;
        }
        URI uri = UriComponentsBuilder.fromUri(base).pathSegment(attemptKey).build().toUri();
        try {
            Answer answer = http.get().uri(uri).retrieve().body(Answer.class);
            return answer == null ? StatusCheckResult.UNAVAILABLE : interpret(psp, attemptKey, answer);
        } catch (RuntimeException e) {
            log.atWarn().addKeyValue("psp", psp).addKeyValue("attemptKey", attemptKey)
                    .addKeyValue("error", e.toString()).log("status check failed");
            return StatusCheckResult.UNAVAILABLE;
        }
    }

    static StatusCheckResult interpret(String psp, String attemptKey, Answer a) {
        String status = a.status() == null ? "" : a.status();
        Optional<DeclineCode> code = a.declineCode() == null ? Optional.empty() : DeclineCodes.find(a.declineCode());
        StatusCheckResult result = switch (status) {
            case "SUCCESS" -> new StatusCheckResult.Resolved(Outcome.SUCCESS);
            case "PENDING" -> StatusCheckResult.STILL_PENDING;
            case "BUSINESS_DECLINE" -> code.filter(DeclineCode::isBusiness)
                    .<StatusCheckResult>map(c -> new StatusCheckResult.Resolved(new Outcome.BusinessDecline(c)))
                    .orElse(null);
            case "TECHNICAL_DECLINE" -> code.filter(DeclineCode::isTechnical)
                    .<StatusCheckResult>map(c -> new StatusCheckResult.Resolved(new Outcome.TechnicalDecline(c)))
                    .orElse(null);
            default -> null;
        };
        if (result == null) {
            log.atWarn().addKeyValue("psp", psp).addKeyValue("attemptKey", attemptKey).addKeyValue("status", status)
                    .addKeyValue("declineCode", a.declineCode()).log("unreadable status answer");
            return StatusCheckResult.UNAVAILABLE;
        }
        return result;
    }
}
