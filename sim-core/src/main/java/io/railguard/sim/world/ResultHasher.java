package io.railguard.sim.world;

import io.railguard.core.outcome.Outcome;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/**
 * SHA-256 over a canonical, line-per-event record of a run (responses and delivered webhooks, in
 * firing order, with ground truth). Two runs are identical iff their hashes match (invariant R6).
 *
 * <pre>
 * R,time,attempt,intent,psp,bank,method,band,amountPaise,response,responseCode,true,trueCode,resolvedAt,webhookAt
 * W,time,attempt,true,trueCode
 * </pre>
 */
public final class ResultHasher {

    private final MessageDigest digest;
    private final List<String> pspIds;
    private final List<String> bankIds;
    private final StringBuilder line = new StringBuilder(160);
    private long records;

    public ResultHasher(List<String> pspIds, List<String> bankIds) {
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by every Java platform", e);
        }
        this.pspIds = List.copyOf(pspIds);
        this.bankIds = List.copyOf(bankIds);
    }

    void recordResponse(Attempt a) {
        line.setLength(0);
        line.append("R,").append(a.respondAt).append(',').append(a.id).append(',').append(a.intentId)
                .append(',').append(pspIds.get(a.psp)).append(',').append(bankIds.get(a.bank))
                .append(',').append(a.method).append(',').append(a.band).append(',').append(a.amountPaise)
                .append(',');
        appendOutcome(a.response);
        line.append(',');
        appendOutcome(a.trueOutcome);
        line.append(',').append(a.resolvedAt).append(',').append(a.webhookAt).append('\n');
        update();
    }

    void recordWebhook(Attempt a) {
        line.setLength(0);
        line.append("W,").append(a.webhookAt).append(',').append(a.id).append(',');
        appendOutcome(a.trueOutcome);
        line.append('\n');
        update();
    }

    /** Records written so far. */
    public long records() {
        return records;
    }

    /** Hex SHA-256 of everything recorded. Call once, at the end of the run. */
    public String finish() {
        return HexFormat.of().formatHex(digest.digest());
    }

    private void appendOutcome(Outcome outcome) {
        line.append(outcome.kind()).append(',');
        switch (outcome) {
            case Outcome.BusinessDecline d -> line.append(d.code().code());
            case Outcome.TechnicalDecline d -> line.append(d.code().code());
            default -> line.append('-');
        }
    }

    private void update() {
        digest.update(line.toString().getBytes(StandardCharsets.UTF_8));
        records++;
    }
}
