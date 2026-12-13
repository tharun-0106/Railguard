package io.railguard.service.engine;

/**
 * The request conflicts with the payment's state (HTTP 409): for example a new attempt for an intent
 * that succeeded, was declined for a business reason or is waiting for an indeterminate attempt.
 */
public final class ConflictException extends RuntimeException {
    public ConflictException(String message) {
        super(message);
    }
}
