package com.kinde.agents.client;

import java.io.IOException;

public interface KindeAgentStore {
    @FunctionalInterface
    interface RefreshOperation {
        KindeAgentToken run() throws IOException, InterruptedException;
    }

    @FunctionalInterface
    interface RegistrationOperation<T> {
        T run() throws IOException, InterruptedException;
    }

    /**
     * Serializes refresh, callback publication, and disconnect operations for the same issuer and resource.
     * Stores shared by multiple processes or instances must use a distributed lock.
     */
    KindeAgentToken withRefreshLock(String issuer, String resourceUrl, RefreshOperation operation)
            throws IOException, InterruptedException;

    /**
     * Returns the shared disconnect generation for a credential slot, initially zero.
     * Reads must be atomic and visible across every instance sharing the store.
     */
    long getDisconnectGeneration(String issuer, String resourceUrl);

    /**
     * Advances the slot's shared generation. Called under {@link #withRefreshLock}; generations
     * must not be reset when a token or registration is deleted.
     */
    void advanceDisconnectGeneration(String issuer, String resourceUrl);

    /**
     * Serializes registration lifecycle operations for the same issuer and redirect URI.
     * Shared stores must use a distributed lock, independent of the resource-scoped refresh lock.
     * When both locks are needed, acquire this lock first.
     */
    <T> T withRegistrationLock(String issuer, String redirectUri, RegistrationOperation<T> operation)
            throws IOException, InterruptedException;

    /** Returns the registration forget generation, initially zero; call under the registration lock. */
    long getRegistrationGeneration(String issuer, String redirectUri);

    /** Advances the shared registration generation under the registration lock; never reset it on deletion. */
    void advanceRegistrationGeneration(String issuer, String redirectUri);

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
