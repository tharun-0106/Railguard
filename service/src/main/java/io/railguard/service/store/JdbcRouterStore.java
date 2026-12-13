package io.railguard.service.store;

import io.railguard.core.payment.PaymentMethod;
import io.railguard.core.routing.Decision;
import io.railguard.core.routing.ObservedOutcome;
import io.railguard.service.store.Rows.Attempt;
import io.railguard.service.store.Rows.DecisionRow;
import io.railguard.service.store.Rows.Intent;
import io.railguard.service.store.Rows.RebuildData;
import io.railguard.service.store.Rows.StatusCheck;
import io.railguard.service.store.Rows.StoredOutcome;
import io.railguard.service.store.Rows.Webhook;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** {@link RouterStore} on Postgres through {@link JdbcClient}. */
public final class JdbcRouterStore implements RouterStore {

    /** A candidate as stored in {@code decisions.candidates}; a non-finite score is stored as null. */
    record CandidateJson(String psp, Double score) {}

    private static final String TERMINAL = "('SUCCEEDED', 'FAILED_DEFINITE')";
    private static final String ATTEMPT_COLUMNS = """
            attempt_id, intent_id, attempt_number, attempt_key, psp, bank, method, created_at,
            response_kind, response_code, responded_at, latency_ms, response_seq,
            final_kind, final_code, final_source, final_at, final_seq""";

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final JsonMapper json;

    public JdbcRouterStore(JdbcClient jdbc, TransactionTemplate tx, JsonMapper json) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.tx = Objects.requireNonNull(tx, "tx");
        this.json = Objects.requireNonNull(json, "json");
    }

    @Override
    public boolean insertIntent(Intent i) {
        return jdbc.sql("""
                        INSERT INTO payment_intents
                            (intent_id, method, amount_paise, amount_band, bank, state, created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT (intent_id) DO NOTHING""")
                .params(i.intentId(), i.method().name(), i.amountPaise(), i.amountBand(), i.bank(), i.state(),
                        ts(i.createdAt()), ts(i.createdAt()))
                .update() == 1;
    }

    @Override
    public Optional<Intent> intent(long intentId) {
        return jdbc.sql("SELECT * FROM payment_intents WHERE intent_id = ?").param(intentId)
                .query(JdbcRouterStore::intent).optional();
    }

    @Override
    public void updateIntentState(long intentId, String state, long atMillis) {
        jdbc.sql("UPDATE payment_intents SET state = ?, updated_at = ? WHERE intent_id = ?")
                .params(state, ts(atMillis), intentId).update();
    }

    @Override
    public void insertAttempt(Attempt a, DecisionRow d) {
        Decision decision = d.decision();
        List<CandidateJson> candidates = decision.candidates().stream()
                .map(c -> new CandidateJson(c.psp(), Double.isFinite(c.score()) ? c.score() : null)).toList();
        String candidatesJson = json.writeValueAsString(candidates);
        tx.executeWithoutResult(status -> {
            jdbc.sql("""
                            INSERT INTO attempts (attempt_id, intent_id, attempt_number, attempt_key, psp, bank, method,
                                                  created_at)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?)""")
                    .params(a.attemptId(), a.intentId(), a.attemptNumber(), a.attemptKey(), a.psp(), a.bank(),
                            a.method().name(), ts(a.createdAt()))
                    .update();
            jdbc.sql("""
                            INSERT INTO decisions (attempt_id, policy, chosen_psp, propensity, candidates, reason,
                                                   decided_at)
                            VALUES (?, ?, ?, ?, ?::jsonb, ?, ?)""")
                    .params(d.attemptId(), decision.policy(), decision.chosenPsp(), decision.propensity(),
                            candidatesJson, decision.reason(), ts(d.decidedAt()))
                    .update();
        });
    }

    @Override
    public Optional<Attempt> attemptByKey(String attemptKey) {
        return jdbc.sql("SELECT " + ATTEMPT_COLUMNS + " FROM attempts WHERE attempt_key = ?").param(attemptKey)
                .query(JdbcRouterStore::attempt).optional();
    }

    @Override
    public void recordResponse(long attemptId, StoredOutcome response, long atMillis, long latencyMs, long seq) {
        jdbc.sql("""
                        UPDATE attempts SET response_kind = ?, response_code = ?, responded_at = ?, latency_ms = ?,
                                            response_seq = ?
                        WHERE attempt_id = ?""")
                .params(response.kind(), response.code(), ts(atMillis), latencyMs, seq, attemptId).update();
    }

    @Override
    public void recordFinal(long attemptId, StoredOutcome outcome, ObservedOutcome.Source source, long atMillis,
            long seq) {
        jdbc.sql("""
                        UPDATE attempts SET final_kind = ?, final_code = ?, final_source = ?, final_at = ?, final_seq = ?
                        WHERE attempt_id = ?""")
                .params(outcome.kind(), outcome.code(), source.name(), ts(atMillis), seq, attemptId).update();
    }

    @Override
    public void insertStatusCheck(StatusCheck c) {
        jdbc.sql("""
                        INSERT INTO status_checks (check_id, attempt_id, psp, bank, customer_initiated, sent_at)
                        VALUES (?, ?, ?, ?, ?, ?)""")
                .params(c.checkId(), c.attemptId(), c.psp(), c.bank(), c.customerInitiated(), ts(c.sentAt()))
                .update();
    }

    @Override
    public void recordStatusCheckResult(long checkId, String result, String resultCode, long answeredAtMillis) {
        jdbc.sql("UPDATE status_checks SET result = ?, result_code = ?, answered_at = ? WHERE check_id = ?")
                .params(result, resultCode, ts(answeredAtMillis), checkId).update();
    }

    @Override
    public boolean insertWebhook(Webhook w) {
        return jdbc.sql("""
                        INSERT INTO webhook_events
                            (psp, event_id, attempt_id, outcome_kind, outcome_code, received_at, applied)
                        VALUES (?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT (psp, event_id) DO NOTHING""")
                .params(w.psp(), w.eventId(), w.attemptId(), w.outcome().kind(), w.outcome().code(),
                        ts(w.receivedAt()), w.applied())
                .update() == 1;
    }

    @Override
    public List<Webhook> unappliedWebhooks(long attemptId) {
        return jdbc.sql("""
                        SELECT * FROM webhook_events WHERE attempt_id = ? AND NOT applied
                        ORDER BY received_at, event_id""")
                .param(attemptId)
                .query((rs, n) -> new Webhook(rs.getString("psp"), rs.getString("event_id"), rs.getLong("attempt_id"),
                        new StoredOutcome(rs.getString("outcome_kind"), rs.getString("outcome_code")),
                        millis(rs, "received_at"), rs.getBoolean("applied")))
                .list();
    }

    @Override
    public void markWebhookApplied(String psp, String eventId) {
        jdbc.sql("UPDATE webhook_events SET applied = TRUE WHERE psp = ? AND event_id = ?").params(psp, eventId)
                .update();
    }

    @Override
    public RebuildData loadRebuild(long sinceMillis) {
        return tx.execute(status -> {
            Timestamp since = ts(sinceMillis);
            List<Intent> open = jdbc.sql("SELECT * FROM payment_intents WHERE state NOT IN " + TERMINAL
                    + " ORDER BY intent_id").query(JdbcRouterStore::intent).list();
            List<Attempt> attempts = jdbc.sql("SELECT " + ATTEMPT_COLUMNS + " FROM attempts a WHERE "
                            + "a.responded_at >= :since OR a.final_at >= :since OR a.intent_id IN "
                            + "(SELECT intent_id FROM payment_intents WHERE state NOT IN " + TERMINAL + ") "
                            + "ORDER BY a.attempt_id")
                    .param("since", since).query(JdbcRouterStore::attempt).list();
            List<StatusCheck> checks = jdbc.sql("""
                            SELECT * FROM status_checks
                            WHERE sent_at >= :since
                               OR attempt_id IN (SELECT attempt_id FROM attempts WHERE final_kind IS NULL
                                                 AND response_kind IN ('PENDING', 'TIMEOUT'))
                            ORDER BY check_id""")
                    .param("since", since).query(JdbcRouterStore::statusCheck).list();
            long firstAttempts = jdbc.sql("SELECT count(*) FROM attempts WHERE attempt_number = 1 AND created_at >= ?")
                    .param(since).query(Long.class).single();
            long allocatorChecks = jdbc.sql(
                            "SELECT count(*) FROM status_checks WHERE NOT customer_initiated AND sent_at >= ?")
                    .param(since).query(Long.class).single();
            long maxSeq = jdbc.sql("""
                            SELECT GREATEST((SELECT max(response_seq) FROM attempts), (SELECT max(final_seq) FROM attempts),
                                            (SELECT max(check_id) FROM status_checks), 0)""")
                    .query(Long.class).single();
            long maxAttemptId = jdbc.sql("SELECT COALESCE(max(attempt_id), 0) FROM attempts").query(Long.class)
                    .single();
            Timestamp maxTime = jdbc.sql("""
                            SELECT GREATEST((SELECT max(updated_at) FROM payment_intents),
                                            (SELECT max(responded_at) FROM attempts), (SELECT max(final_at) FROM attempts),
                                            (SELECT max(sent_at) FROM status_checks),
                                            (SELECT max(answered_at) FROM status_checks),
                                            (SELECT max(received_at) FROM webhook_events))""")
                    .query(Timestamp.class).optional().orElse(null);
            return new RebuildData(open, attempts, checks, firstAttempts, allocatorChecks, maxSeq, maxAttemptId,
                    maxTime == null ? Long.MIN_VALUE : maxTime.getTime());
        });
    }

    @Override
    public List<Attempt> attemptsOf(long intentId) {
        return jdbc.sql("SELECT " + ATTEMPT_COLUMNS + " FROM attempts WHERE intent_id = ? ORDER BY attempt_number")
                .param(intentId).query(JdbcRouterStore::attempt).list();
    }

    @Override
    public List<DecisionRow> decisionsOf(long intentId) {
        return jdbc.sql("""
                        SELECT d.* FROM decisions d JOIN attempts a ON a.attempt_id = d.attempt_id
                        WHERE a.intent_id = ? ORDER BY a.attempt_number""")
                .param(intentId)
                .query((rs, n) -> {
                    CandidateJson[] stored = json.readValue(rs.getString("candidates"), CandidateJson[].class);
                    List<Decision.Candidate> candidates = new ArrayList<>();
                    for (CandidateJson c : stored) {
                        candidates.add(new Decision.Candidate(c.psp(), c.score() == null ? Double.NaN : c.score()));
                    }
                    Decision d = new Decision(rs.getString("policy"), candidates, rs.getString("chosen_psp"),
                            rs.getDouble("propensity"), rs.getString("reason"));
                    return new DecisionRow(rs.getLong("attempt_id"), d, millis(rs, "decided_at"));
                })
                .list();
    }

    @Override
    public List<StatusCheck> statusChecksOf(long intentId) {
        return jdbc.sql("""
                        SELECT c.* FROM status_checks c JOIN attempts a ON a.attempt_id = c.attempt_id
                        WHERE a.intent_id = ? ORDER BY c.check_id""")
                .param(intentId).query(JdbcRouterStore::statusCheck).list();
    }

    // --- mapping ---

    private static Intent intent(ResultSet rs, int row) throws SQLException {
        return new Intent(rs.getLong("intent_id"), PaymentMethod.valueOf(rs.getString("method")),
                rs.getLong("amount_paise"), rs.getInt("amount_band"), rs.getString("bank"), rs.getString("state"),
                millis(rs, "created_at"));
    }

    private static Attempt attempt(ResultSet rs, int row) throws SQLException {
        String responseKind = rs.getString("response_kind");
        String finalKind = rs.getString("final_kind");
        String source = rs.getString("final_source");
        return new Attempt(rs.getLong("attempt_id"), rs.getLong("intent_id"), rs.getInt("attempt_number"),
                rs.getString("attempt_key"), rs.getString("psp"), rs.getString("bank"),
                PaymentMethod.valueOf(rs.getString("method")), millis(rs, "created_at"),
                responseKind == null ? null : new StoredOutcome(responseKind, rs.getString("response_code")),
                nullableMillis(rs, "responded_at"), nullableLong(rs, "latency_ms"), nullableLong(rs, "response_seq"),
                finalKind == null ? null : new StoredOutcome(finalKind, rs.getString("final_code")),
                source == null ? null : ObservedOutcome.Source.valueOf(source), nullableMillis(rs, "final_at"),
                nullableLong(rs, "final_seq"));
    }

    private static StatusCheck statusCheck(ResultSet rs, int row) throws SQLException {
        return new StatusCheck(rs.getLong("check_id"), rs.getLong("attempt_id"), rs.getString("psp"),
                rs.getString("bank"), rs.getBoolean("customer_initiated"), millis(rs, "sent_at"),
                rs.getString("result"), rs.getString("result_code"), nullableMillis(rs, "answered_at"));
    }

    private static Timestamp ts(long millis) {
        return new Timestamp(millis);
    }

    private static long millis(ResultSet rs, String column) throws SQLException {
        return rs.getTimestamp(column).getTime();
    }

    private static Long nullableMillis(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.getTime();
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long v = rs.getLong(column);
        return rs.wasNull() ? null : v;
    }
}
