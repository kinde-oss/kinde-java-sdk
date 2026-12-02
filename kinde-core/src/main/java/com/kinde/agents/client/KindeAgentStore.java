package com.kinde.agents.client;

import java.io.IOException;

public interface KindeAgentStore {
    @FunctionalInterface
    interface RefreshOperation {
        KindeAgentToken run() throws IOException, InterruptedException;
    }

    /**
     * Serializes refresh and disconnect operations for the same issuer and resource.
     * Stores shared by multiple processes or instances must use a distributed lock.
     */
    KindeAgentToken withRefreshLock(String issuer, String resourceUrl, RefreshOperation operation)
            throws IOException, InterruptedException;

    KindeAgentRegistration getRegistration(String issuer, String redirectUri);

    void saveRegistration(String issuer, String redirectUri, KindeAgentRegistration registration);

    void deleteRegistration(String issuer, String redirectUri);

    /** Atomically deletes the registration only if the stored value still equals {@code expected}. */
    boolean deleteRegistrationIfUnchanged(String issuer, String redirectUri, KindeAgentRegistration expected);

    KindeAgentToken getToken(String issuer, String resourceUrl);

    void saveToken(String issuer, String resourceUrl, KindeAgentToken token);

    void deleteToken(String issuer, String resourceUrl);

    /** Atomically deletes the token only if the stored value still equals {@code expected}. */
    boolean deleteTokenIfUnchanged(String issuer, String resourceUrl, KindeAgentToken expected);

    /** Atomically replaces the token only if the stored value still equals {@code expected}. */
    boolean replaceTokenIfUnchanged(String issuer, String resourceUrl, KindeAgentToken expected, KindeAgentToken token);
}
