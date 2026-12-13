package io.railguard.service.engine;

/** The intent, attempt or PSP named does not exist (HTTP 404). */
public final class NotFoundException extends RuntimeException {
    public NotFoundException(String message) {
        super(message);
    }
}
