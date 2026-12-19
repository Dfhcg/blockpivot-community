package com.blockpivot.platform.api;

import java.util.Objects;
import java.util.UUID;

/** Stable non-sensitive platform error envelope. */
public record PlatformError(Code code, String message, boolean retryable, UUID traceId) {
    public enum Code { AUTH_REQUIRED, AUTH_DENIED, SIGNATURE_INVALID, SIGNATURE_TIME_INVALID, REPLAY_DETECTED, FORBIDDEN, NOT_FOUND, VALIDATION_FAILED, CONFLICT, INTERNAL_ERROR }
    public PlatformError { Objects.requireNonNull(code); Objects.requireNonNull(traceId); if (message == null || message.isBlank() || message.length() > 160 || message.codePoints().anyMatch(Character::isISOControl)) throw new IllegalArgumentException("Invalid public error message"); }
    public static PlatformError of(Code code, boolean retryable) { return new PlatformError(code, safeMessage(code), retryable, UUID.randomUUID()); }
    private static String safeMessage(Code code) { return switch(code) {
        case AUTH_REQUIRED -> "Authentication is required"; case AUTH_DENIED, SIGNATURE_INVALID -> "Request could not be authenticated";
        case SIGNATURE_TIME_INVALID -> "Request timestamp is outside the allowed window"; case REPLAY_DETECTED -> "Request was already processed";
        case FORBIDDEN -> "Operation is not permitted"; case NOT_FOUND -> "Resource was not found";
        case VALIDATION_FAILED -> "Request validation failed"; case CONFLICT -> "Request conflicts with current state";
        case INTERNAL_ERROR -> "Request could not be completed";
    }; }
}
