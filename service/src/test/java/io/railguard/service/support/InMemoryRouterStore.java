package io.railguard.service.support;

import io.railguard.core.routing.ObservedOutcome;
import io.railguard.service.store.RouterStore;
import io.railguard.service.store.Rows;
import io.railguard.service.store.Rows.Attempt;
import io.railguard.service.store.Rows.DecisionRow;
import io.railguard.service.store.Rows.Intent;
import io.railguard.service.store.Rows.RebuildData;
import io.railguard.service.store.Rows.StatusCheck;
import io.railguard.service.store.Rows.StoredOutcome;
import io.railguard.service.store.Rows.Webhook;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** {@link RouterStore} in memory, with the same semantics as the Postgres store, for fast engine tests. */
public final class InMemoryRouterStore implements RouterStore {

    private final Map<Long, Intent> intents = new TreeMap<>();
    private final Map<Long, Long> intentUpdatedAt = new TreeMap<>();
    private final Map<Long, Attempt> attempts = new TreeMap<>();
    private final Map<Long, DecisionRow> decisions = new TreeMap<>();
    private final Map<Long, StatusCheck> checks = new TreeMap<>();
    private final Map<String, Webhook> webhooks = new LinkedHashMap<>();

    @Override
    public synchronized boolean insertIntent(Intent intent) {
        if (intents.containsKey(intent.intentId())) {
            return false;
        }
        intents.put(intent.intentId(), intent);
        intentUpdatedAt.put(intent.intentId(), intent.createdAt());
        return true;
    }

    @Override
    public synchronized Optional<Intent> intent(long intentId) {
        return Optional.ofNullable(intents.get(intentId));
    }

    @Override
    public synchronized void updateIntentState(long intentId, String state, long atMillis) {
        Intent i = intents.get(intentId);
        intents.put(intentId, new Intent(i.intentId(), i.method(), i.amountPaise(), i.amountBand(), i.bank(), state,
                i.createdAt()));
        intentUpdatedAt.put(intentId, atMillis);
    }

    @Override
    public synchronized void insertAttempt(Attempt attempt, DecisionRow decision) {
        if (attempts.containsKey(attempt.attemptId())
                || attempts.values().stream().anyMatch(a -> a.attemptKey().equals(attempt.attemptKey()))) {
            throw new IllegalStateException("duplicate attempt " + attempt);
        }
        if (!(decision.decision().propensity() > 0 && decision.decision().propensity() <= 1)) {
            throw new IllegalStateException("propensity CHECK violated: " + decision);
        }
        attempts.put(attempt.attemptId(), attempt);
        decisions.put(decision.attemptId(), decision);
    }

    @Override
    public synchronized Optional<Attempt> attemptByKey(String attemptKey) {
        return attempts.values().stream().filter(a -> a.attemptKey().equals(attemptKey)).findFirst();
    }

    @Override
    public synchronized void recordResponse(long attemptId, StoredOutcome response, long atMillis, long latencyMs,
            long seq) {
        Attempt a = attempts.get(attemptId);
        attempts.put(attemptId, new Attempt(a.attemptId(), a.intentId(), a.attemptNumber(), a.attemptKey(), a.psp(),
                a.bank(), a.method(), a.createdAt(), response, atMillis, latencyMs, seq, a.finalOutcome(),
                a.finalSource(), a.finalAt(), a.finalSeq()));
    }

    @Override
    public synchronized void recordFinal(long attemptId, StoredOutcome outcome, ObservedOutcome.Source source,
            long atMillis, long seq) {
        Attempt a = attempts.get(attemptId);
        attempts.put(attemptId, new Attempt(a.attemptId(), a.intentId(), a.attemptNumber(), a.attemptKey(), a.psp(),
                a.bank(), a.method(), a.createdAt(), a.response(), a.respondedAt(), a.latencyMs(), a.responseSeq(),
                outcome, source, atMillis, seq));
    }

    @Override
    public synchronized void insertStatusCheck(StatusCheck check) {
        if (checks.putIfAbsent(check.checkId(), check) != null) {
            throw new IllegalStateException("duplicate check id " + check.checkId());
        }
    }

    @Override
    public synchronized void recordStatusCheckResult(long checkId, String result, String resultCode,
            long answeredAtMillis) {
        StatusCheck c = checks.get(checkId);
        checks.put(checkId, new StatusCheck(c.checkId(), c.attemptId(), c.psp(), c.bank(), c.customerInitiated(),
                c.sentAt(), result, resultCode, answeredAtMillis));
    }

    @Override
    public synchronized boolean insertWebhook(Webhook w) {
        return webhooks.putIfAbsent(w.psp() + '|' + w.eventId(), w) == null;
    }

    @Override
    public synchronized List<Webhook> unappliedWebhooks(long attemptId) {
        return webhooks.values().stream().filter(w -> w.attemptId() == attemptId && !w.applied())
                .sorted(Comparator.comparingLong(Webhook::receivedAt).thenComparing(Webhook::eventId)).toList();
    }

    @Override
    public synchronized void markWebhookApplied(String psp, String eventId) {
        Webhook w = webhooks.get(psp + '|' + eventId);
        webhooks.put(psp + '|' + eventId, new Webhook(w.psp(), w.eventId(), w.attemptId(), w.outcome(),
                w.receivedAt(), true));
    }

    @Override
    public synchronized RebuildData loadRebuild(long since) {
        List<Intent> open = intents.values().stream().filter(i -> !Rows.TERMINAL_STATES.contains(i.state()))
                .toList();
        Set<Long> openIds = open.stream().map(Intent::intentId).collect(Collectors.toSet());
        List<Attempt> replay = attempts.values().stream()
                .filter(a -> (a.respondedAt() != null && a.respondedAt() >= since)
                        || (a.finalAt() != null && a.finalAt() >= since) || openIds.contains(a.intentId()))
                .toList();
        Set<Long> openAttempts = attempts.values().stream()
                .filter(a -> a.finalOutcome() == null && a.response() != null
                        && (a.response().kind().equals("PENDING") || a.response().kind().equals("TIMEOUT")))
                .map(Attempt::attemptId).collect(Collectors.toSet());
        List<StatusCheck> replayChecks = checks.values().stream()
                .filter(c -> c.sentAt() >= since || openAttempts.contains(c.attemptId())).toList();
        long firstAttempts = attempts.values().stream()
                .filter(a -> a.attemptNumber() == 1 && a.createdAt() >= since).count();
        long allocatorChecks = checks.values().stream().filter(c -> !c.customerInitiated() && c.sentAt() >= since)
                .count();
        long maxSeq = 0;
        long maxTime = Long.MIN_VALUE;
        for (Attempt a : attempts.values()) {
            maxSeq = max(maxSeq, a.responseSeq(), a.finalSeq());
            maxTime = max(maxTime, a.respondedAt(), a.finalAt());
        }
        for (StatusCheck c : checks.values()) {
            maxSeq = Math.max(maxSeq, c.checkId());
            maxTime = max(maxTime, c.sentAt(), c.answeredAt());
        }
        for (long t : intentUpdatedAt.values()) {
            maxTime = Math.max(maxTime, t);
        }
        for (Webhook w : webhooks.values()) {
            maxTime = Math.max(maxTime, w.receivedAt());
        }
        long maxAttemptId = attempts.isEmpty() ? 0 : ((TreeMap<Long, Attempt>) attempts).lastKey();
        return new RebuildData(open, replay, replayChecks, firstAttempts, allocatorChecks, maxSeq, maxAttemptId,
                maxTime);
    }

    @Override
    public synchronized List<Attempt> attemptsOf(long intentId) {
        return attempts.values().stream().filter(a -> a.intentId() == intentId)
                .sorted(Comparator.comparingInt(Attempt::attemptNumber)).toList();
    }

    @Override
    public synchronized List<DecisionRow> decisionsOf(long intentId) {
        return attemptsOf(intentId).stream().map(a -> decisions.get(a.attemptId())).toList();
    }

    @Override
    public synchronized List<StatusCheck> statusChecksOf(long intentId) {
        Set<Long> ids = attemptsOf(intentId).stream().map(Attempt::attemptId).collect(Collectors.toSet());
        return checks.values().stream().filter(c -> ids.contains(c.attemptId())).toList();
    }

    // --- for invariant checks ---

    public synchronized Collection<Intent> allIntents() {
        return new ArrayList<>(intents.values());
    }

    public synchronized List<Attempt> allAttempts() {
        return new ArrayList<>(attempts.values());
    }

    public synchronized List<DecisionRow> allDecisions() {
        return new ArrayList<>(decisions.values());
    }

    public synchronized List<StatusCheck> allChecks() {
        return new ArrayList<>(checks.values());
    }

    private static long max(long current, Long... values) {
        for (Long v : values) {
            if (v != null) {
                current = Math.max(current, v);
            }
        }
        return current;
    }
}
