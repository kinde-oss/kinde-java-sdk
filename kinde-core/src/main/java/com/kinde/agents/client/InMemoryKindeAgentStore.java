package com.kinde.agents.client;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

public final class InMemoryKindeAgentStore implements KindeAgentStore {
    private final ConcurrentMap<String, KindeAgentRegistration> registrations = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, KindeAgentToken> tokens = new ConcurrentHashMap<>();

    @Override
    public KindeAgentRegistration getRegistration(String issuer, String redirectUri) {
        return registrations.get(issuer + "\n" + redirectUri);
    }

    @Override
    public void saveRegistration(String issuer, String redirectUri, KindeAgentRegistration registration) {
        registrations.put(issuer + "\n" + redirectUri, registration);
    }

    @Override
    public void deleteRegistration(String issuer, String redirectUri) {
        registrations.remove(issuer + "\n" + redirectUri);
    }

    @Override
    public boolean deleteRegistrationIfUnchanged(String issuer, String redirectUri, KindeAgentRegistration expected) {
        return registrations.remove(issuer + "\n" + redirectUri, expected);
    }

    @Override
    public KindeAgentToken getToken(String issuer, String resourceUrl) {
        return tokens.get(issuer + "\n" + resourceUrl);
    }

    @Override
    public void saveToken(String issuer, String resourceUrl, KindeAgentToken token) {
        tokens.put(issuer + "\n" + resourceUrl, token);
    }

    @Override
    public void deleteToken(String issuer, String resourceUrl) {
        tokens.remove(issuer + "\n" + resourceUrl);
    }

    @Override
    public boolean deleteTokenIfUnchanged(String issuer, String resourceUrl, KindeAgentToken expected) {
        return tokens.remove(issuer + "\n" + resourceUrl, expected);
    }

    @Override
    public boolean replaceTokenIfUnchanged(
            String issuer, String resourceUrl, KindeAgentToken expected, KindeAgentToken token) {
        return tokens.replace(issuer + "\n" + resourceUrl, expected, token);
    }
}
