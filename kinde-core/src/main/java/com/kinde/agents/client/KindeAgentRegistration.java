package com.kinde.agents.client;

public record KindeAgentRegistration(
        String clientId,
        String clientSecret,
        String tokenEndpointAuthMethod,
        long clientSecretExpiresAt) {

    public boolean expiresSoon() {
        return clientSecretExpiresAt > 0
                && clientSecretExpiresAt < java.time.Instant.now().plusSeconds(86_400).getEpochSecond();
    }

    @Override
    public String toString() {
        return "KindeAgentRegistration[clientId=" + clientId + ", clientSecret=<redacted>"
                + ", tokenEndpointAuthMethod=" + tokenEndpointAuthMethod
                + ", clientSecretExpiresAt=" + clientSecretExpiresAt + "]";
    }
}
