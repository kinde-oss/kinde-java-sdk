package com.kinde.agents.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Flow;
import org.junit.jupiter.api.Test;

class KindeAgentClientTest {
    private static final String RESOURCE = "https://api.example.com/mcp";
    private static final String ISSUER = "https://tenant.kinde.com/oauth2/agents/app-id";
    private static final String AS_METADATA =
            "https://tenant.kinde.com/.well-known/oauth-authorization-server/oauth2/agents/app-id";

    @Test
    void cimdIsPreferredAndAuthorizationNeverRequestsOpenid() throws Exception {
        List<HttpRequest> requests = new ArrayList<>();
        HttpClient httpClient = mockClient(requests, true);
        KindeAgentClient client = new KindeAgentClient(
                KindeAgentClientOptions.builder()
                        .resourceUrl(RESOURCE)
                        .clientMetadataUrl("https://agent.example.com/oauth/client.json")
                        .redirectUri("https://agent.example.com/oauth/callback")
                        .scopes(List.of("openid profile"))
                        .build(),
                httpClient,
                new InMemoryKindeAgentStore());

        KindeAgentAuthorizationRequest request = client.beginAuthorization(List.of("email openid"));

        assertTrue(request.authorizationUrl().contains("client_id=https%3A%2F%2Fagent.example.com"));
        assertTrue(request.authorizationUrl().contains("scope=profile+email"));
        assertFalse(request.authorizationUrl().contains("openid"));
        assertFalse(requests.stream().anyMatch(http -> http.uri().getPath().endsWith("/register")));
        assertTrue(request.authorizationUrl().contains("code_challenge_method=S256"));
    }

    @Test
    void dcrUsesReturnedSecretAndRefreshTokenSurvivesNonRotatingRefresh() throws Exception {
        List<HttpRequest> requests = new ArrayList<>();
        HttpClient httpClient = mockClient(requests, false);
        KindeAgentClient client = new KindeAgentClient(
                KindeAgentClientOptions.builder()
                        .resourceUrl(RESOURCE)
                        .clientName("Java agent")
                        .redirectUri("http://127.0.0.1:53682/callback")
                        .build(),
                httpClient,
                new InMemoryKindeAgentStore());

        KindeAgentAuthorizationRequest authorization = client.beginAuthorization();
        assertTrue(requests.stream().anyMatch(http -> http.uri().getPath().endsWith("/register")));
        client.completeAuthorization("auth-code", authorization.state());
        KindeAgentToken token = client.getStoredToken();

        assertEquals("access-token", token.accessToken());
        assertEquals("refresh-token", token.refreshToken());
        assertEquals("agent-secret", token.clientSecret());
        HttpRequest registrationRequest = requests.stream()
                .filter(http -> http.uri().getPath().endsWith("/register"))
                .findFirst()
                .orElseThrow();
        assertTrue(body(registrationRequest).contains("\"token_endpoint_auth_method\":\"none\""));
        HttpRequest tokenRequest = requests.stream()
                .filter(http -> http.uri().getPath().endsWith("/token"))
                .findFirst()
                .orElseThrow();
        String body = body(tokenRequest);
        assertEquals("Basic " + java.util.Base64.getEncoder().encodeToString(
                        "dcr-client:agent-secret".getBytes(StandardCharsets.UTF_8)),
                tokenRequest.headers().firstValue("Authorization").orElseThrow());
        String verifier = formParameter(body, "code_verifier");
        String challenge = formParameter(URI.create(authorization.authorizationUrl()).getRawQuery(), "code_challenge");
        assertEquals(java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                java.security.MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII))),
                challenge);
        assertFalse(body.contains("openid"));

        KindeAgentToken refreshed = client.refresh();

        assertEquals("refreshed-access-token", refreshed.accessToken());
        assertEquals("refresh-token", refreshed.refreshToken());
    }

    @Test
    void enforcesIssuerPolicyBeforeTokenExchange() throws Exception {
        List<HttpRequest> requests = new ArrayList<>();
        KindeAgentClient client = dcrClient(mockClient(requests, false), new InMemoryKindeAgentStore());
        var state = client.beginAuthorization().state();
        assertThrows(IllegalArgumentException.class, () -> client.completeAuthorization(
                "fixture-code", state, "https://other.example.com"));
        assertFalse(requests.stream().anyMatch(http -> http.uri().getPath().endsWith("/token")));

        var next = client.beginAuthorization().state();
        assertEquals("access-token", client.completeAuthorization("fixture-code", next, ISSUER).accessToken());
    }

    @Test
    void readsPreviouslyStoredTokenWhenDiscoveryNeedsAnAuthenticationChallenge() throws Exception {
        List<HttpRequest> requests = new ArrayList<>();
        String metadataUrl = "https://api.example.com/resource-info";
        HttpClient http = mockClient(requests, false, request -> {
            if (request.uri().toString().equals(RESOURCE)) {
                return response(401, "", "Bearer resource_metadata=\"" + metadataUrl + "\"");
            }
            if (request.uri().toString().equals(metadataUrl)) {
                return response(200, "{\"resource\":\"" + RESOURCE + "\",\"authorization_servers\":[\"" + ISSUER + "\"]}");
            }
            return null;
        });
        var store = new InMemoryKindeAgentStore();
        var original = authorizedClient(http, store);
        assertEquals(original.getStoredToken(), dcrClient(http, store).getAccessToken());
        assertEquals(2, requests.stream().filter(r -> r.uri().toString().equals(metadataUrl)).count());
    }

    @Test
    void rejectsDiscoveryMetadataForADifferentResourceIdentifier() throws Exception {
        List<HttpRequest> requests = new ArrayList<>();
        var client = dcrClient(mockClient(requests, false, request ->
                request.uri().getPath().equals("/.well-known/oauth-protected-resource/mcp")
                        ? response(200, "{\"resource\":\"https://api.example.com\","
                                + "\"authorization_servers\":[\"" + ISSUER + "\"]}") : null),
                new InMemoryKindeAgentStore());

        assertThrows(IOException.class, client::beginAuthorization);
        assertFalse(requests.stream().anyMatch(r -> r.uri().toString().equals(AS_METADATA)));
    }

    @Test
    void disconnectKeepsAFailedRevocationRetryableWithoutRestoringTheGrant() throws Exception {
        List<HttpRequest> requests = new ArrayList<>();
        var client = authorizedClient(mockClient(requests, false, request ->
                request.uri().getPath().endsWith("/revoke")
                        && requests.stream().filter(r -> r.uri().equals(request.uri())).count() == 1
                        ? response(503, "{}") : null), new InMemoryKindeAgentStore());

        assertThrows(IOException.class, client::disconnect);
        assertNull(client.getStoredToken());
        client.disconnect();
        client.disconnect();
        assertEquals(2, requests.stream().filter(r -> r.uri().getPath().endsWith("/revoke")).count());
    }

    @Test
    void registrationNotFoundDoesNotEraseAUsableGrant() throws Exception {
        List<HttpRequest> requests = new ArrayList<>();
        var store = new InMemoryKindeAgentStore();
        var client = authorizedClient(mockClient(requests, false, request ->
                request.uri().getPath().endsWith("/register")
                        && requests.stream().filter(r -> r.uri().equals(request.uri())).count() == 2
                        ? response(404, "{}") : null), store);
        var usable = client.getAccessToken();
        store.deleteRegistration(ISSUER, "http://127.0.0.1:53682/callback");

        assertThrows(IOException.class, client::beginAuthorization);
        assertEquals(usable, client.getAccessToken());
    }

    @Test
    void retainsAShortLivedTokenWithoutRefreshUntilItExpires() throws Exception {
        var store = new InMemoryKindeAgentStore();
        var client = dcrClient(mockClient(new ArrayList<>(), false), store);
        long now = java.time.Instant.now().getEpochSecond();
        var shortLived = new KindeAgentToken("short-lived", null, now + 30, "offline", "agent", null, "none");
        store.saveToken(ISSUER, RESOURCE, shortLived);
        assertEquals(shortLived, client.getAccessToken());

        store.saveToken(ISSUER, RESOURCE, new KindeAgentToken(
                "expired", null, now - 1, "offline", "agent", null, "none"));
        assertThrows(KindeAgentAuthorizationRequiredException.class, client::getAccessToken);
        assertNull(client.getStoredToken());
    }

    @Test
    void acceptsAnIpv6LoopbackRedirectInCimd() {
        var redirects = List.of("http://[::1]:53682/callback", "http://127.0.0.1:53682/callback",
                "https://agent.example.com/callback");
        assertEquals(redirects, KindeClientMetadataDocument.build(
                "https://agent.example.com/client.json", "Agent", redirects, null, null).get("redirect_uris"));
    }

    @Test
    void invalidClientDuringRefreshRenewsRegistrationAndRequiresAuthorizationAgain() throws Exception {
        List<HttpRequest> requests = new ArrayList<>();
        KindeAgentClient client = new KindeAgentClient(
                KindeAgentClientOptions.builder()
                        .resourceUrl(RESOURCE)
                        .redirectUri("http://127.0.0.1:53682/callback")
                        .build(),
                mockClient(requests, false, request -> isRefresh(request)
                        ? response(401, "{\"error\":\"invalid_client\"}") : null),
                new InMemoryKindeAgentStore());

        KindeAgentAuthorizationRequest authorization = client.beginAuthorization();
        client.completeAuthorization("auth-code", authorization.state());

        IOException exception = org.junit.jupiter.api.Assertions.assertThrows(
                IOException.class, client::refresh);

        assertTrue(exception.getMessage().contains("complete authorization again"));
        assertEquals(2, requests.stream().filter(http -> http.uri().getPath().endsWith("/register")).count());
        assertNull(client.getStoredToken());
    }

    @Test
    void failedRegistrationRenewalDiscardsRejectedCredentials() throws Exception {
        List<HttpRequest> requests = new ArrayList<>();
        var store = new InMemoryKindeAgentStore();
        var client = authorizedClient(mockClient(requests, false, request -> {
            if (isRefresh(request)) {
                return response(401, "{\"error\":\"invalid_client\"}");
            }
            if (request.uri().getPath().endsWith("/register")
                    && requests.stream().filter(r -> r.uri().equals(request.uri())).count() == 2) {
                return response(503, "{}");
            }
            return null;
        }), store);

        assertThrows(IOException.class, client::refresh);
        assertNull(store.getRegistration(ISSUER, "http://127.0.0.1:53682/callback"));
        client.beginAuthorization();
        assertEquals(3, requests.stream().filter(r -> r.uri().getPath().endsWith("/register")).count());
    }

    @Test
    void refreshKeepsGrantedScopeWhenResponseOmitsIt() throws Exception {
        var client = authorizedClient(mockClient(new ArrayList<>(), false, request -> isRefresh(request)
                ? response(200, "{\"access_token\":\"next\",\"refresh_token\":\"new-refresh\",\"expires_in\":3600}")
                : null), new InMemoryKindeAgentStore());

        var refreshed = client.refresh();
        assertEquals("offline", refreshed.scope());
        assertEquals("new-refresh", refreshed.refreshToken());
        assertEquals(refreshed, client.getStoredToken());
    }

    @Test
    void refreshUsesNewScopeWhenResponseIncludesIt() throws Exception {
        var client = authorizedClient(mockClient(new ArrayList<>(), false, request -> isRefresh(request)
                ? response(200, "{\"access_token\":\"next\",\"scope\":\"reduced\",\"expires_in\":3600}")
                : null), new InMemoryKindeAgentStore());
        assertEquals("reduced", client.refresh().scope());
    }

    @Test
    void preRegisteredSecretRequiresAndUsesTheConfiguredTrustedIssuer() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> KindeAgentClientOptions.builder()
                .resourceUrl(RESOURCE).clientId("configured").clientSecret("secret")
                .redirectUri("http://127.0.0.1:53682/callback").build());
        List<HttpRequest> requests = new ArrayList<>();
        var options = KindeAgentClientOptions.builder().resourceUrl(RESOURCE).clientId("configured")
                .clientSecret("secret").trustedIssuer("https://different.example/issuer")
                .redirectUri("http://127.0.0.1:53682/callback").build();
        var client = new KindeAgentClient(options, mockClient(requests, false), new InMemoryKindeAgentStore());
        assertThrows(IOException.class, client::beginAuthorization);
        assertFalse(requests.stream().anyMatch(r -> r.uri().getPath().endsWith("/token")));

        var trustedOptions = KindeAgentClientOptions.builder().resourceUrl(RESOURCE).clientId("configured")
                .clientSecret("secret").trustedIssuer(ISSUER)
                .redirectUri("http://127.0.0.1:53682/callback").build();
        var trusted = new KindeAgentClient(trustedOptions, mockClient(requests, false), new InMemoryKindeAgentStore());
        var authorization = trusted.beginAuthorization();
        assertEquals("access-token", trusted.completeAuthorization("code", authorization.state()).accessToken());
    }

    @Test
    void storedConfiguredCredentialsAreNotRefreshedOrRevokedAtAnotherIssuer() throws Exception {
        List<HttpRequest> requests = new ArrayList<>();
        var store = new InMemoryKindeAgentStore();
        store.saveToken(ISSUER, RESOURCE, new KindeAgentToken("access", "refresh",
                1, "offline", "configured", "secret", "client_secret_basic"));
        var options = KindeAgentClientOptions.builder().resourceUrl(RESOURCE).clientId("configured")
                .clientSecret("secret").trustedIssuer("https://different.example/issuer")
                .redirectUri("http://127.0.0.1:53682/callback").build();
        var client = new KindeAgentClient(options, mockClient(requests, false), store);
        assertThrows(IOException.class, client::refresh);
        assertThrows(IOException.class, client::disconnect);
        assertFalse(requests.stream().anyMatch(r -> r.uri().getPath().endsWith("/token")
                || r.uri().getPath().endsWith("/revoke")));
    }

    @Test
    void rejectsCimdClientIdWithoutDocumentPath() {
        assertThrows(IllegalArgumentException.class, () -> KindeClientMetadataDocument.build(
                "https://agent.example.com",
                "Example",
                List.of("https://agent.example.com/callback"),
                null,
                null));
    }

    @Test
    void cimdDocumentRejectsRedirectOnAnotherHostAndCustomScheme() {
        assertThrows(IllegalArgumentException.class, () -> KindeClientMetadataDocument.build(
                "https://agent.example.com/oauth/client.json",
                "Example",
                List.of("https://other.example.com/callback"),
                null,
                null));
        assertThrows(IllegalArgumentException.class, () -> KindeClientMetadataDocument.build(
                "https://agent.example.com/oauth/client.json",
                "Example",
                List.of("myapp://callback"),
                null,
                null));
    }

    @Test
    void rejectsInsecureAuthorizationServerIssuerFromResourceMetadata() throws Exception {
        List<HttpRequest> requests = new ArrayList<>();
        HttpClient httpClient = mock(HttpClient.class);
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenAnswer(invocation -> {
            HttpRequest request = invocation.getArgument(0);
            requests.add(request);
            return response(200, """
                    {"resource":"https://api.example.com/mcp",
                     "authorization_servers":["http://attacker.example"]}
                    """);
        });
        KindeAgentClient client = new KindeAgentClient(
                KindeAgentClientOptions.builder()
                        .resourceUrl(RESOURCE)
                        .redirectUri("http://127.0.0.1:53682/callback")
                        .build(),
                httpClient,
                new InMemoryKindeAgentStore());

        assertThrows(IOException.class, client::beginAuthorization);
        assertFalse(requests.stream().anyMatch(http -> "attacker.example".equals(http.uri().getHost())));
    }

    @Test
    void fetchRefreshesOnceWhenTheResourceRejectsTheTokenAndRetries() throws Exception {
        List<HttpRequest> requests = new ArrayList<>();
        HttpClient httpClient = mockClient(requests, false, request -> {
            if (!isResourceCall(request)) {
                return null;
            }
            return "Bearer refreshed-access-token".equals(request.headers().firstValue("Authorization").orElseThrow())
                    ? response(200, "ok")
                    : response(401, "", "Bearer error=\"invalid_token\"");
        });
        KindeAgentClient client = authorizedClient(httpClient, new InMemoryKindeAgentStore());

        List<Integer> handled = new ArrayList<>();
        HttpResponse<String> response = client.fetch(HttpRequest.newBuilder(URI.create(RESOURCE)).build(), info -> {
            handled.add(info.statusCode());
            return HttpResponse.BodySubscribers.ofString(StandardCharsets.UTF_8);
        });

        assertEquals(200, response.statusCode());
        assertEquals(List.of(200), handled);
        assertEquals(1, requests.stream().filter(KindeAgentClientTest::isRefreshQuietly).count());
        assertEquals(2, requests.stream().filter(KindeAgentClientTest::isResourceCall).count());
    }

    @Test
    void fetchTurnsInsufficientScopeIntoAStepUpAuthorization() throws Exception {
        List<HttpRequest> requests = new ArrayList<>();
        HttpClient httpClient = mockClient(requests, false, request -> isResourceCall(request)
                ? response(403, "", "Bearer error=\"insufficient_scope\", scope=\"offline write:docs\"")
                : null);
        KindeAgentClient client = authorizedClient(httpClient, new InMemoryKindeAgentStore());

        KindeAgentAuthorizationRequiredException exception = assertThrows(
                KindeAgentAuthorizationRequiredException.class,
                () -> client.fetch(HttpRequest.newBuilder(URI.create(RESOURCE)).build(),
                        info -> { throw new AssertionError("A discarded 403 must not open the caller's body"); }));

        assertEquals(List.of("offline", "write:docs"), exception.getRequiredScopes());
        String stepUp = client.beginAuthorization(exception.getRequiredScopes()).authorizationUrl();
        assertTrue(stepUp.contains("write%3Adocs"));
    }

    @Test
    void fetchNeverSendsTheTokenToAnotherOrigin() throws Exception {
        List<HttpRequest> requests = new ArrayList<>();
        KindeAgentClient client = authorizedClient(mockClient(requests, false), new InMemoryKindeAgentStore());
        int sent = requests.size();

        assertThrows(IllegalArgumentException.class, () -> client.fetch(
                HttpRequest.newBuilder(URI.create("https://evil.example.com/mcp")).build(),
                HttpResponse.BodyHandlers.ofString()));
        assertEquals(sent, requests.size());
        assertTrue(client.coversResource(URI.create(RESOURCE + "/tools")));
        assertFalse(client.coversResource(URI.create(RESOURCE + "-other/tools")));
        assertFalse(client.coversResource(URI.create(RESOURCE + "/./tools")));
    }

    @Test
    void invalidGrantKeepsATokenAnotherClientAlreadyRotated() throws Exception {
        List<HttpRequest> requests = new ArrayList<>();
        KindeAgentStore store = new InMemoryKindeAgentStore();
        KindeAgentToken rotated = new KindeAgentToken("other-access-token", "rotated-refresh-token",
                java.time.Instant.now().plusSeconds(30).getEpochSecond(), "offline",
                "dcr-client", "agent-secret", "client_secret_basic");
        KindeAgentClient client = authorizedClient(mockClient(requests, false, request -> {
            if (!isRefresh(request)) {
                return null;
            }
            store.saveToken(ISSUER, RESOURCE, rotated);
            return response(400, "{\"error\":\"invalid_grant\"}");
        }), store);

        assertEquals(rotated, client.refresh());
        assertEquals(rotated, client.getStoredToken());
    }

    @Test
    void invalidGrantWithoutANewerTokenRequiresAuthorizationAgain() throws Exception {
        List<HttpRequest> requests = new ArrayList<>();
        KindeAgentClient client = authorizedClient(mockClient(requests, false, request -> isRefresh(request)
                ? response(400, "{\"error\":\"invalid_grant\"}") : null), new InMemoryKindeAgentStore());

        assertThrows(KindeAgentAuthorizationRequiredException.class, client::refresh);
        assertNull(client.getStoredToken());
    }

    @Test
    void successfulRefreshDoesNotRestoreATokenRemovedByAnotherClient() throws Exception {
        List<HttpRequest> requests = new ArrayList<>();
        var store = new InMemoryKindeAgentStore();
        var client = authorizedClient(mockClient(requests, false, request -> {
            if (isRefresh(request)) {
                store.deleteToken(ISSUER, RESOURCE);
            }
            return null;
        }), store);

        assertThrows(KindeAgentAuthorizationRequiredException.class, client::refresh);
        assertNull(client.getStoredToken());
    }

    @Test
    void cachesAuthorizationServerMetadataAcrossAuthorizations() throws Exception {
        List<HttpRequest> requests = new ArrayList<>();
        KindeAgentClient client = dcrClient(mockClient(requests, false), new InMemoryKindeAgentStore());

        client.beginAuthorization();
        client.beginAuthorization();

        assertEquals(1, requests.stream().filter(http -> http.uri().toString().equals(AS_METADATA)).count());
    }

    @Test
    void readsTheFirstBearerChallengeAcrossSchemes() {
        BearerChallenge challenge = BearerChallenge.parse(List.of(
                "Basic realm=\"x\", Bearer resource_metadata=\"https://api.example.com/.well-known/oauth-protected-resource/mcp\", "
                        + "error=\"insufficient_scope\", scope=\"a b\""));

        assertEquals("insufficient_scope", challenge.error());
        assertEquals("a b", challenge.scope());
        assertEquals("https://api.example.com/.well-known/oauth-protected-resource/mcp", challenge.resourceMetadata());
        assertNull(BearerChallenge.parse(List.of("Basic realm=\"x\"")));
        assertEquals("invalid_token", BearerChallenge.parse(List.of(
                "Bearer error=\"insufficient_scope", "Bearer error=\"invalid_token\"")).error());
    }

    @Test
    void clientSecretRequiresAConfiguredClientId() {
        assertThrows(IllegalArgumentException.class, () -> KindeAgentClientOptions.builder()
                .resourceUrl(RESOURCE)
                .clientSecret("secret")
                .redirectUri("http://127.0.0.1:53682/callback")
                .build());
    }

    @FunctionalInterface
    private interface Responder {
        /** Returns a response that overrides the default authorization-server behaviour, or {@code null}. */
        HttpResponse<String> respond(HttpRequest request) throws Exception;
    }

    private static HttpClient mockClient(List<HttpRequest> requests, boolean cimdSupported) throws Exception {
        return mockClient(requests, cimdSupported, request -> null);
    }

    private static HttpClient mockClient(
            List<HttpRequest> requests,
            boolean cimdSupported,
            Responder override) throws Exception {
        HttpClient client = mock(HttpClient.class);
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenAnswer(invocation -> {
            HttpRequest request = invocation.getArgument(0);
            requests.add(request);
            HttpResponse<String> overridden = override.respond(request);
            if (overridden != null) {
                if (isResourceCall(request)) {
                    HttpResponse.BodyHandler<?> handler = invocation.getArgument(1);
                    HttpResponse.ResponseInfo info = mock(HttpResponse.ResponseInfo.class);
                    int status = overridden.statusCode();
                    HttpHeaders headers = overridden.headers();
                    when(info.statusCode()).thenReturn(status);
                    when(info.headers()).thenReturn(headers);
                    handler.apply(info);
                }
                return overridden;
            }

            String path = request.uri().getPath();
            if (path.endsWith("/.well-known/oauth-protected-resource/mcp")) {
                return response(200, """
                        {"resource":"https://api.example.com/mcp",
                         "authorization_servers":["%s"]}
                        """.formatted(ISSUER));
            }
            if (request.uri().toString().equals(AS_METADATA)) {
                return response(200, """
                        {"issuer":"%s",
                         "authorization_endpoint":"%s/authorize",
                         "token_endpoint":"%s/token",
                         "registration_endpoint":"%s/register",
                         "revocation_endpoint":"%s/revoke",
                         "code_challenge_methods_supported":["S256"],
                         "client_id_metadata_document_supported":%s}
                        """.formatted(ISSUER, ISSUER, ISSUER, ISSUER, ISSUER, cimdSupported));
            }
            if (path.endsWith("/register")) {
                return response(201, """
                        {"client_id":"dcr-client","client_secret":"agent-secret",
                         "token_endpoint_auth_method":"client_secret_basic",
                         "client_secret_expires_at":%d}
                        """.formatted(java.time.Instant.now().plusSeconds(3_000_000).getEpochSecond()));
            }
            if (path.endsWith("/token")) {
                String body = body(request);
                if (body.contains("grant_type=refresh_token")) {
                    return response(200, """
                            {"access_token":"refreshed-access-token","expires_in":3600,"scope":"offline"}
                            """);
                }
                return response(200, """
                        {"access_token":"access-token","refresh_token":"refresh-token",
                         "expires_in":3600,"scope":"offline"}
                        """);
            }
            if (path.endsWith("/revoke")) {
                return response(200, "{}");
            }
            return response(404, "{}");
        });
        return client;
    }

    private static HttpResponse<String> response(int status, String body) {
        return response(status, body, null);
    }

    private static HttpResponse<String> response(int status, String body, String wwwAuthenticate) {
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body);
        when(response.headers()).thenReturn(HttpHeaders.of(
                wwwAuthenticate == null ? Map.of() : Map.of("WWW-Authenticate", List.of(wwwAuthenticate)),
                (name, value) -> true));
        return response;
    }

    private static boolean isRefresh(HttpRequest request) throws Exception {
        return request.uri().getPath().endsWith("/token") && body(request).contains("grant_type=refresh_token");
    }

    private static boolean isRefreshQuietly(HttpRequest request) {
        try {
            return isRefresh(request);
        } catch (Exception exception) {
            throw new AssertionError(exception);
        }
    }

    private static boolean isResourceCall(HttpRequest request) {
        return request.uri().toString().equals(RESOURCE) && request.headers().firstValue("Authorization").isPresent();
    }

    private static KindeAgentClient dcrClient(HttpClient httpClient, KindeAgentStore store) {
        return new KindeAgentClient(
                KindeAgentClientOptions.builder()
                        .resourceUrl(RESOURCE)
                        .redirectUri("http://127.0.0.1:53682/callback")
                        .build(),
                httpClient,
                store);
    }

    private static KindeAgentClient authorizedClient(HttpClient httpClient, KindeAgentStore store) throws Exception {
        KindeAgentClient client = dcrClient(httpClient, store);
        KindeAgentAuthorizationRequest authorization = client.beginAuthorization();
        client.completeAuthorization("auth-code", authorization.state());
        return client;
    }

    private static String formParameter(String form, String name) {
        return java.util.Arrays.stream(form.split("&"))
                .filter(pair -> pair.startsWith(name + "="))
                .map(pair -> java.net.URLDecoder.decode(pair.substring(name.length() + 1), StandardCharsets.UTF_8))
                .findFirst().orElseThrow();
    }

    private static String body(HttpRequest request) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<>() {
            private Flow.Subscription subscription;

            @Override
            public void onSubscribe(Flow.Subscription value) {
                subscription = value;
                value.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(ByteBuffer item) {
                byte[] bytes = new byte[item.remaining()];
                item.get(bytes);
                output.writeBytes(bytes);
            }

            @Override
            public void onError(Throwable throwable) {
                throw new AssertionError(throwable);
            }

            @Override
            public void onComplete() {
            }
        });
        return output.toString(StandardCharsets.UTF_8);
    }
}
