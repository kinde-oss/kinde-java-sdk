package com.kinde.agents.client;

import java.io.IOException;
import java.util.List;

/**
 * Signals that the user must (re)authorize the agent, for example because no token is stored, the refresh
 * token was rejected, or the resource requested a scope step-up. Call
 * {@link KindeAgentClient#beginAuthorization(java.util.Collection)} with {@link #getRequiredScopes()}.
 */
public final class KindeAgentAuthorizationRequiredException extends IOException {
    private final List<String> requiredScopes;

    public KindeAgentAuthorizationRequiredException(String message) {
        this(message, List.of());
    }

    public KindeAgentAuthorizationRequiredException(String message, List<String> requiredScopes) {
        super(message);
        this.requiredScopes = List.copyOf(requiredScopes);
    }

    public List<String> getRequiredScopes() {
        return requiredScopes;
    }
}
