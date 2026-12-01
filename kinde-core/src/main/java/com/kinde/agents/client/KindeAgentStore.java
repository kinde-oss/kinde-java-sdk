package com.kinde.agents.client;

public interface KindeAgentStore {
    KindeAgentRegistration getRegistration(String issuer, String redirectUri);

    void saveRegistration(String issuer, String redirectUri, KindeAgentRegistration registration);

    void deleteRegistration(String issuer, String redirectUri);

    KindeAgentToken getToken(String issuer, String resourceUrl);

    void saveToken(String issuer, String resourceUrl, KindeAgentToken token);

    void deleteToken(String issuer, String resourceUrl);

    /** Atomically deletes the token only if the stored value still equals {@code expected}. */
    boolean deleteTokenIfUnchanged(String issuer, String resourceUrl, KindeAgentToken expected);

    /** Atomically replaces the token only if the stored value still equals {@code expected}. */
    boolean replaceTokenIfUnchanged(String issuer, String resourceUrl, KindeAgentToken expected, KindeAgentToken token);
}
