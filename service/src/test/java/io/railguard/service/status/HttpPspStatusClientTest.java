package io.railguard.service.status;

import static org.assertj.core.api.Assertions.assertThat;

import io.railguard.core.outcome.DeclineCodes;
import io.railguard.core.outcome.Outcome;
import io.railguard.core.status.StatusCheckResult;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

class HttpPspStatusClientTest {

    @Test
    void readsEveryAnswerAndRefusesWhatItCannotRead() {
        assertThat(read("SUCCESS", null)).isEqualTo(new StatusCheckResult.Resolved(Outcome.SUCCESS));
        assertThat(read("PENDING", null)).isEqualTo(StatusCheckResult.STILL_PENDING);
        assertThat(read("TECHNICAL_DECLINE", "XY"))
                .isEqualTo(new StatusCheckResult.Resolved(new Outcome.TechnicalDecline(DeclineCodes.require("XY"))));
        assertThat(read("BUSINESS_DECLINE", "ZM"))
                .isEqualTo(new StatusCheckResult.Resolved(new Outcome.BusinessDecline(DeclineCodes.require("ZM"))));
        assertThat(read("BUSINESS_DECLINE", "XY")).as("wrong category").isEqualTo(StatusCheckResult.UNAVAILABLE);
        assertThat(read("TECHNICAL_DECLINE", null)).isEqualTo(StatusCheckResult.UNAVAILABLE);
        assertThat(read("TIMEOUT", null)).isEqualTo(StatusCheckResult.UNAVAILABLE);
        assertThat(read(null, null)).isEqualTo(StatusCheckResult.UNAVAILABLE);
    }

    @Test
    void aPspWithoutStatusUrlIsUnavailable() {
        assertThat(new HttpPspStatusClient(Map.of(), Duration.ofSeconds(1)).check("psp-a", "1-1"))
                .isEqualTo(StatusCheckResult.UNAVAILABLE);
    }

    private static StatusCheckResult read(String status, String code) {
        return HttpPspStatusClient.interpret("psp-a", "1-1", new HttpPspStatusClient.Answer(status, code));
    }
}
