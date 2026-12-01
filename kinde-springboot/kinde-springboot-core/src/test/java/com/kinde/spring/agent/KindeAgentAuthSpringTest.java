package com.kinde.spring.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.kinde.agents.KindeAgentAuthContext;
import com.kinde.agents.KindeAgentAuthException;
import com.kinde.agents.KindeAgentAuthOptions;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;

class KindeAgentAuthSpringTest {
    private static final String DOMAIN = "https://tenant.kinde.com";
    private static final String RESOURCE = "https://api.example.com/mcp";

    @Test
    void acceptsJwtWithKindeDomainIssuerAndConfiguredResourceAudience() throws KindeAgentAuthException {
        JwtDecoder decoder = token -> jwt(URI.create(DOMAIN), List.of(RESOURCE));
        KindeAgentAuthContext context = verifier(decoder).verify("token");

        assertEquals("agent-user", context.getUserId());
        assertEquals(List.of("tools:read"), context.getPermissions());
    }

    @Test
    void rejectsScopedIssuerAndMismatchedAudience() {
        JwtDecoder scopedIssuerDecoder = token -> jwt(
                URI.create(DOMAIN + "/oauth2/agents/app-id"), List.of(RESOURCE));
        JwtDecoder wrongAudienceDecoder = token -> jwt(
                URI.create(DOMAIN), List.of("https://api.example.com/other"));

        assertThrows(KindeAgentAuthException.class, () -> verifier(scopedIssuerDecoder).verify("token"));
        assertThrows(KindeAgentAuthException.class, () -> verifier(wrongAudienceDecoder).verify("token"));
    }

    private static com.kinde.agents.KindeTokenVerifier verifier(JwtDecoder decoder) {
        KindeAgentAuthOptions options = KindeAgentAuthOptions.builder()
                .domain(DOMAIN)
                .applicationClientId("app-id")
                .resourceUrl(RESOURCE)
                .build();
        return KindeAgentAuthSpring.jwtTokenVerifier(decoder, options);
    }

    private static Jwt jwt(URI issuer, List<String> audiences) {
        return Jwt.withTokenValue("token")
                .header("alg", "RS256")
                .issuer(issuer.toString())
                .audience(audiences)
                .expiresAt(Instant.now().plusSeconds(600))
                .subject("agent-user")
                .claim("permissions", List.of("tools:read"))
                .build();
    }
}
