package com.kinde.agents.client;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class KindeAgentCredentialRedactionTest {
    @Test
    void tokenToStringRedactsBearerAndClientCredentials() {
        String value = new KindeAgentToken(
                "access-token-secret",
                "refresh-token-secret",
                1_800_000_000L,
                "offline",
                "client-id",
                "client-secret",
                "client_secret_post").toString();

        assertFalse(value.contains("access-token-secret"));
        assertFalse(value.contains("refresh-token-secret"));
        assertFalse(value.contains("client-secret"));
        assertTrue(value.contains("accessToken=<redacted>"));
        assertTrue(value.contains("clientId=client-id"));
    }

    @Test
    void registrationToStringRedactsClientSecret() {
        String value = new KindeAgentRegistration(
                "client-id", "client-secret", "client_secret_post", 1_800_000_000L).toString();

        assertFalse(value.contains("client-secret"));
        assertTrue(value.contains("clientSecret=<redacted>"));
        assertTrue(value.contains("clientId=client-id"));
    }
}
