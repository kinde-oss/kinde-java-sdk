package com.kinde.agents;

public final class KindeAgentAuthException extends Exception {
    public enum Failure {
        MISSING_TOKEN,
        INVALID_TOKEN,
        AUTHORIZATION_SERVER_UNAVAILABLE
    }

    private final Failure failure;

    public KindeAgentAuthException(Failure failure, String message) {
        super(message);
        this.failure = failure;
    }

    public KindeAgentAuthException(Failure failure, String message, Throwable cause) {
        super(message, cause);
        this.failure = failure;
    }

    public Failure getFailure() {
        return failure;
    }

    public int getHttpStatus() {
        return switch (failure) {
            case MISSING_TOKEN, INVALID_TOKEN -> 401;
            case AUTHORIZATION_SERVER_UNAVAILABLE -> 503;
        };
    }
}
