package io.railguard.service.engine;

/** The request is well-formed but its content is not acceptable (HTTP 400). */
public final class InvalidRequestException extends RuntimeException {
    public InvalidRequestException(String message) {
        super(message);
    }
}
