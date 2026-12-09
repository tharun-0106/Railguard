package io.railguard.service.web;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Liveness probe: answers as long as the process can serve HTTP. Deliberately does not touch the
 * database or downstream PSPs; readiness and component health live under {@code /actuator/health}.
 */
@RestController
public class HealthzController {

    /** Response body of {@code GET /healthz}. */
    public record Healthz(String status) {}

    private static final Healthz UP = new Healthz("UP");

    @GetMapping("/healthz")
    public Healthz healthz() {
        return UP;
    }
}
