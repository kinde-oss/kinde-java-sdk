package com.kinde.agents;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class KindeAgentAuthTest {
    private static final String DOMAIN = "https://tenant.kinde.com";
    private static final String RESOURCE = "https://api.example.com/mcp";
    private static final String CLIENT_ID = "0123456789abcdef0123456789abcdef";

    @Test
    void derivesScopedIssuerAndAdvertisesOfflineScope() {
        KindeAgentAuthOptions options = options().build();

        assertEquals(DOMAIN + "/oauth2/agents/" + CLIENT_ID, options.getIssuer());
        assertEquals(DOMAIN + "/.well-known/oauth-authorization-server/oauth2/agents/" + CLIENT_ID,
                options.getAuthorizationServerMetadataUrl());
        assertEquals("https://api.example.com/.well-known/oauth-protected-resource/mcp",
                options.getProtectedResourceMetadataUrl());
        assertEquals(List.of("offline"), options.getScopesSupported());
    }

    @Test
    void keepsOfflineWhenCustomScopesAreProvided() {
        KindeAgentAuthOptions options = options().scopesSupported(List.of("profile")).build();

        assertEquals(List.of("profile", "offline"), options.getScopesSupported());
    }

    @Test
    void challengeQuotesAndEscapesMetadataUrl() {
        assertEquals("Bearer resource_metadata=\"https://api.example.com/a\\\\\\\"b\"",
                KindeAuthChallenge.missingToken("https://api.example.com/a\\\"b"));
        assertEquals("Bearer error=\"invalid_token\", error_description=\"The access token is invalid\", "
                        + "resource_metadata=\"https://api.example.com/mcp\"",
                KindeAuthChallenge.invalidToken("https://api.example.com/mcp"));
    }

    @Test
    void introspectionUsesApplicationCredentialsAndChecksAudience() throws Exception {
        HttpClient client = mock(HttpClient.class);
        when(client.followRedirects()).thenReturn(HttpClient.Redirect.NEVER);
        long expiry = Instant.now().plusSeconds(600).getEpochSecond();
        HttpResponse<String> response = response(200, """
                {"active":true,"sub":"kp_user","scope":"offline profile","client_id":"agent",
                 "aud":["https://other.example.com","https://api.example.com/mcp"]}
                """);
        when(client.sendAsync(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenAnswer(invocation -> CompletableFuture.completedFuture(response));
        KindeIntrospectionTokenVerifier verifier = new KindeIntrospectionTokenVerifier(
                options().build(), client);

        KindeAgentAuthContext context = verifier.verify(jwtPayload("""
                {"sub":"kp_user","email":"user@example.com","org_code":"org",
                 "permissions":["read:docs"],"roles":[{"key":"admin"}],"exp":%d}
                """.formatted(expiry)));

        var request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(client).sendAsync(request.capture(), any(HttpResponse.BodyHandler.class));
        assertEquals(options().build().getIntrospectionUrl(), request.getValue().uri().toString());
        assertEquals("POST", request.getValue().method());
        assertEquals("Basic " + Base64.getEncoder().encodeToString(
                        (CLIENT_ID + ":application-secret").getBytes(StandardCharsets.UTF_8)),
                request.getValue().headers().firstValue("Authorization").orElseThrow());
        assertEquals(expiry, context.getExpiresAt());

        assertEquals("kp_user", context.getUserId());
        assertEquals("user@example.com", context.getEmail());
        assertEquals("org", context.getOrgCode());
        assertEquals(List.of("read:docs"), context.getPermissions());
        assertEquals(List.of("admin"), context.getRoles());
        assertEquals(List.of("offline", "profile"), context.getScopes());
        assertTrue(context.hasPermission("read:docs"));
        assertFalse(context.hasPermission("write:docs"));
    }

    @Test
    void introspectionRejectsWrongAudience() throws Exception {
        HttpClient client = mock(HttpClient.class);
        when(client.followRedirects()).thenReturn(HttpClient.Redirect.NEVER);
        HttpResponse<String> response = response(200, "{\"active\":true,\"aud\":\"https://other.example.com\"}");
        when(client.sendAsync(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenAnswer(invocation -> CompletableFuture.completedFuture(response));
        KindeIntrospectionTokenVerifier verifier = new KindeIntrospectionTokenVerifier(
                options().build(), client);

        KindeAgentAuthException exception = assertThrows(
                KindeAgentAuthException.class, () -> verifier.verify(jwtPayload("{\"sub\":\"kp_user\"}")));

        assertEquals(KindeAgentAuthException.Failure.INVALID_TOKEN, exception.getFailure());
    }

    @Test
    void failedIntrospectionIsUnavailableNotAnInvalidToken() throws Exception {
        HttpClient client = mock(HttpClient.class);
        when(client.followRedirects()).thenReturn(HttpClient.Redirect.NEVER);
        HttpResponse<String> response = response(503, "{}");
        when(client.sendAsync(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenAnswer(invocation -> CompletableFuture.completedFuture(response));
        KindeIntrospectionTokenVerifier verifier = new KindeIntrospectionTokenVerifier(
                options().build(), client);

        KindeAgentAuthException exception = assertThrows(
                KindeAgentAuthException.class, () -> verifier.verify(jwtPayload("{\"sub\":\"kp_user\"}")));

        assertEquals(KindeAgentAuthException.Failure.AUTHORIZATION_SERVER_UNAVAILABLE, exception.getFailure());
        assertEquals(503, exception.getHttpStatus());
    }

    @Test
    void kindeTokenInactiveResponseIsAnInvalidTokenButBadCredentialsAreUnavailable() throws Exception {
        HttpClient client = mock(HttpClient.class);
        when(client.followRedirects()).thenReturn(HttpClient.Redirect.NEVER);
        HttpResponse<String> inactive = response(401, "{\"error\":\"token_inactive\"}");
        HttpResponse<String> unauthorized = response(401, "{\"error\":\"request_unauthorized\"}");
        when(client.sendAsync(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenAnswer(invocation -> CompletableFuture.completedFuture(inactive))
                .thenAnswer(invocation -> CompletableFuture.completedFuture(unauthorized));
        KindeIntrospectionTokenVerifier verifier = new KindeIntrospectionTokenVerifier(options().build(), client);
        String token = jwtPayload("{\"sub\":\"kp_user\"}");

        assertEquals(KindeAgentAuthException.Failure.INVALID_TOKEN,
                assertThrows(KindeAgentAuthException.class, () -> verifier.verify(token)).getFailure());
        assertEquals(KindeAgentAuthException.Failure.AUTHORIZATION_SERVER_UNAVAILABLE,
                assertThrows(KindeAgentAuthException.class, () -> verifier.verify(token)).getFailure());
    }

    @Test
    void introspectionRejectsClientsThatFollowRedirects() {
        HttpClient client = mock(HttpClient.class);
        when(client.followRedirects()).thenReturn(HttpClient.Redirect.NORMAL);
        KindeIntrospectionTokenVerifier verifier = new KindeIntrospectionTokenVerifier(options().build(), client);

        assertThrows(IllegalStateException.class, () -> verifier.verify(jwtPayload("{\"sub\":\"kp_user\"}")));
    }

    @Test
    void introspectionTimesOutAndCancelsAnIncompleteResponseBody() {
        HttpClient client = mock(HttpClient.class);
        when(client.followRedirects()).thenReturn(HttpClient.Redirect.NEVER);
        var exchange = new CompletableFuture<HttpResponse<String>>();
        when(client.sendAsync(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenAnswer(invocation -> {
                    HttpResponse.BodyHandler<Object> handler = invocation.getArgument(1);
                    HttpResponse.ResponseInfo info = mock(HttpResponse.ResponseInfo.class);
                    when(info.statusCode()).thenReturn(200);
                    when(info.headers()).thenReturn(HttpHeaders.of(Map.of(), (name, value) -> true));
                    HttpResponse.BodySubscriber<Object> subscriber = handler.apply(info);
                    subscriber.onSubscribe(new Flow.Subscription() {
                        @Override
                        public void request(long count) {}

                        @Override
                        public void cancel() {}
                    });
                    return exchange;
                });
        KindeIntrospectionTokenVerifier verifier = new KindeIntrospectionTokenVerifier(
                options().requestTimeout(Duration.ofMillis(50)).build(), client);

        KindeAgentAuthException exception = assertThrows(
                KindeAgentAuthException.class, () -> verifier.verify(jwtPayload("{\"sub\":\"kp_user\"}")));

        assertEquals(KindeAgentAuthException.Failure.AUTHORIZATION_SERVER_UNAVAILABLE, exception.getFailure());
        assertTrue(exchange.isCancelled());
    }

    @Test
    void rejectsNonHttpsDomainAndResource() {
        assertThrows(IllegalArgumentException.class,
                () -> KindeAgentAuthOptions.builder()
                        .domain("http://tenant.kinde.com")
                        .applicationClientId(CLIENT_ID)
                        .applicationClientSecret("secret")
                        .resourceUrl(RESOURCE)
                        .build());
        assertThrows(IllegalArgumentException.class,
                () -> options().resourceUrl("https://api.example.com/mcp?token=bad").build());
    }

    private static KindeAgentAuthOptions.Builder options() {
        return KindeAgentAuthOptions.builder()
                .domain(DOMAIN)
                .applicationClientId(CLIENT_ID)
                .applicationClientSecret("application-secret")
                .resourceUrl(RESOURCE);
    }

    private static HttpResponse<String> response(int status, String body) {
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body);
        return response;
    }

    private static String jwtPayload(String claims) {
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        return encoder.encodeToString("{\"alg\":\"RS256\"}".getBytes(StandardCharsets.UTF_8))
                + "." + encoder.encodeToString(claims.getBytes(StandardCharsets.UTF_8))
                + "." + encoder.encodeToString("signature".getBytes(StandardCharsets.UTF_8));
    }
}
