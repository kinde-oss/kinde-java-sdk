package com.kinde.spring.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.kinde.agents.KindeAgentAuthContext;
import com.kinde.agents.KindeAgentAuthException;
import com.kinde.agents.KindeAgentAuthOptions;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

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

    @Test
    void rejectsJwtWithoutAudience() {
        JwtDecoder decoder = token -> Jwt.withTokenValue(token).header("alg", "RS256")
                .issuer(DOMAIN).expiresAt(Instant.now().plusSeconds(600)).build();
        assertEquals(401, assertThrows(KindeAgentAuthException.class, () -> verifier(decoder).verify("token"))
                .getHttpStatus());
    }

    @Test
    void distinguishesInvalidTokensFromDecoderServiceFailures() {
        JwtDecoder invalid = token -> { throw new BadJwtException("invalid"); };
        JwtDecoder unavailable = token -> { throw new JwtException("key service unavailable"); };
        assertEquals(401, assertThrows(KindeAgentAuthException.class, () -> verifier(invalid).verify("token"))
                .getHttpStatus());
        assertEquals(503, assertThrows(KindeAgentAuthException.class, () -> verifier(unavailable).verify("token"))
                .getHttpStatus());
    }

    @Test
    void agentAuthenticationDoesNotMutateTheExistingSessionContext() throws Exception {
        var existing = SecurityContextHolder.createEmptyContext();
        var browser = UsernamePasswordAuthenticationToken.authenticated("browser", "unused", List.of());
        existing.setAuthentication(browser);
        SecurityContextHolder.setContext(existing);
        try {
            var options = KindeAgentAuthOptions.builder().domain(DOMAIN)
                    .applicationClientId("app-id").resourceUrl(RESOURCE).build();
            var agent = new KindeAgentAuthContext("agent-token", "agent-user", null, null,
                    List.of(), List.of(), List.of("offline"), "agent", 1, Map.of());
            var filter = new KindeAgentAuthFilter(new com.kinde.agents.KindeAgentAuth(options, token -> agent));
            var request = new MockHttpServletRequest("GET", "/mcp");
            request.addHeader("Authorization", "Bearer agent-token");
            filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {
                assertNotSame(existing, SecurityContextHolder.getContext());
                assertSame(agent, SecurityContextHolder.getContext().getAuthentication().getPrincipal());
            });
            assertSame(browser, existing.getAuthentication());
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void matchesTheResourcePathWithTheServletContextPrefix() {
        var options = KindeAgentAuthOptions.builder().domain(DOMAIN)
                .applicationClientId("app-id").resourceUrl("https://api.example.com/app/mcp").build();
        var filter = new KindeAgentAuthFilter(new com.kinde.agents.KindeAgentAuth(options, token -> null));
        var request = new MockHttpServletRequest("POST", "/app/mcp/tools");
        request.setContextPath("/app");
        assertFalse(filter.shouldNotFilter(request));
        request.setRequestURI("/app/health");
        assertTrue(filter.shouldNotFilter(request));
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
