package com.winlator.ai;

/** Raised when model output is not strict JSON or touches a non-whitelisted value. */
public final class AiValidationException extends Exception {
    public AiValidationException(String message) {
        super(message);
    }

    public AiValidationException(String message, Throwable cause) {
        super(message, cause);
    }
}
