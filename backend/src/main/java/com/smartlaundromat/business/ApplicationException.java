package com.smartlaundromat.business;

// One exception type for expected problems. The reason decides the HTTP status.
public class ApplicationException extends RuntimeException {
    private final Reason reason;

    // reason says what kind of problem it is. message is what the user sees.
    public ApplicationException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    // The kind of problem. ApiExceptionHandler uses it to pick the HTTP status.
    public Reason reason() {
        return reason;
    }

    // The kinds of problem. ApiExceptionHandler turns each one into an HTTP status.
    public enum Reason {
        INVALID_INPUT, NOT_FOUND, CONFLICT, PAYMENT_NOT_CONFIGURED, PAYMENT_PROVIDER_ERROR, AI_UNAVAILABLE
    }
}
