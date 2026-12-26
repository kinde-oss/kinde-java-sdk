package com.kinde.agents.client;

import java.io.IOException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.ReentrantLock;

public final class InMemoryKindeAgentStore implements KindeAgentStore {
    private final ConcurrentMap<String, KindeAgentRegistration> registrations = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, KindeAgentToken> tokens = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Long> disconnectGenerations = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Long> registrationGenerations = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, LockEntry> refreshLocks = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, LockEntry> registrationLocks = new ConcurrentHashMap<>();

    private static final class LockEntry {
        private final ReentrantLock lock = new ReentrantLock();
        private int users;
    }

    @Override
    public long getDisconnectGeneration(String issuer, String resourceUrl) {
        return disconnectGenerations.getOrDefault(issuer + "\n" + resourceUrl, 0L);
    }

    @Override
    public void advanceDisconnectGeneration(String issuer, String resourceUrl) {
        disconnectGenerations.merge(issuer + "\n" + resourceUrl, 1L, Math::addExact);
    }

    @Override
    public KindeAgentToken withRefreshLock(String issuer, String resourceUrl, RefreshOperation operation)
            throws IOException, InterruptedException {
        return withLock(refreshLocks, issuer + "\n" + resourceUrl, operation::run);
    }

    @Override
    public <T> T withRegistrationLock(String issuer, String redirectUri, RegistrationOperation<T> operation)
            throws IOException, InterruptedException {
        return withLock(registrationLocks, issuer + "\n" + redirectUri, operation);
    }

    @Override
    public long getRegistrationGeneration(String issuer, String redirectUri) {
        return registrationGenerations.getOrDefault(issuer + "\n" + redirectUri, 0L);
    }

    @Override
    public void advanceRegistrationGeneration(String issuer, String redirectUri) {
        registrationGenerations.merge(issuer + "\n" + redirectUri, 1L, Math::addExact);
    }

    private static <T> T withLock(ConcurrentMap<String, LockEntry> locks, String key,
            RegistrationOperation<T> operation) throws IOException, InterruptedException {
        LockEntry entry = locks.compute(key, (ignored, current) -> {
            LockEntry result = current == null ? new LockEntry() : current;
            result.users++;
            return result;
        });
        try {
            entry.lock.lockInterruptibly();
            try {
                return operation.run();
            } finally {
                entry.lock.unlock();
            }
        } finally {
            locks.compute(key, (ignored, current) -> --current.users == 0 ? null : current);
        }
    }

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
