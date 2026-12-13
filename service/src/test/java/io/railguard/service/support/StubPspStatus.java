package io.railguard.service.support;

import io.railguard.core.status.StatusCheckResult;
import io.railguard.service.status.PspStatusClient;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/** A PSP status API that answers what the test set per attempt key, STILL_PENDING otherwise. */
public final class StubPspStatus implements PspStatusClient {

    public record Call(String psp, String attemptKey, boolean virtualThread) {}

    private final Map<String, StatusCheckResult> answers = new ConcurrentHashMap<>();
    private final List<Call> calls = new ArrayList<>();
    private volatile Function<String, StatusCheckResult> fallback = key -> StatusCheckResult.STILL_PENDING;

    public void answer(String attemptKey, StatusCheckResult result) {
        answers.put(attemptKey, result);
    }

    /** What attempts without a set answer get. */
    public void otherwise(Function<String, StatusCheckResult> fallback) {
        this.fallback = fallback;
    }

    @Override
    public StatusCheckResult check(String psp, String attemptKey) {
        synchronized (calls) {
            calls.add(new Call(psp, attemptKey, Thread.currentThread().isVirtual()));
        }
        StatusCheckResult set = answers.get(attemptKey);
        return set != null ? set : fallback.apply(attemptKey);
    }

    public List<Call> calls() {
        synchronized (calls) {
            return List.copyOf(calls);
        }
    }
}
