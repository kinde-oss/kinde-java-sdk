package com.kinde.exceptions;

/**
 * Thrown when the ID token returned for an authorization code does not belong to this login:
 * wrong issuer, audience or nonce, expired, or malformed. The tokens must not be used.
 */
public class InvalidIdTokenException extends RuntimeException {

    public InvalidIdTokenException(String message) {
        super(message);
    }

    public InvalidIdTokenException(String message, Throwable cause) {
        super(message, cause);
    }
}
