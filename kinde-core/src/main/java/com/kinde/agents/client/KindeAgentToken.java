package com.kinde.agents.client;

import java.time.Instant;

public record KindeAgentToken(
        String accessToken,
        String refreshToken,
        long expiresAt,
        String scope,
        String clientId,
        String clientSecret,
        String tokenEndpointAuthMethod) {

    public boolean expiresSoon() {
        return Instant.now().getEpochSecond() >= expiresAt - 60;
    }

    @Override
    public String toString() {
        return "KindeAgentToken[accessToken=<redacted>, refreshToken=<redacted>, expiresAt=" + expiresAt
                + ", scope=" + scope + ", clientId=" + clientId + ", clientSecret=<redacted>"
                + ", tokenEndpointAuthMethod=" + tokenEndpointAuthMethod + "]";
    }
}
