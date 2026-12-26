package com.kinde.agents.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.doAnswer;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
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
    void disconnectInvalidatesPendingAuthorizationAndPreventsLateCallback() throws Exception {
        List<HttpRequest> requests = new ArrayList<>();
        var store = new InMemoryKindeAgentStore();
        var client = dcrClient(mockClient(requests, false), store);
        var authorization = client.beginAuthorization();

        client.disconnect(true);

        assertThrows(IllegalArgumentException.class,
                () -> client.completeAuthorization("late-code", authorization.state()));
        assertNull(store.getToken(ISSUER, RESOURCE));
        assertFalse(requests.stream().anyMatch(request -> request.uri().getPath().endsWith("/token")));
    }

    @Test
    void disconnectInvalidatesAnotherInstancesPendingCallback() throws Exception {
        List<HttpRequest> requests = new ArrayList<>();
        var store = new InMemoryKindeAgentStore();
        var http = mockClient(requests, false);
        var owner = dcrClient(http, store);
        var other = dcrClient(http, store);
        var authorization = owner.beginAuthorization();

        other.disconnect();

        assertThrows(IllegalArgumentException.class,
                () -> owner.completeAuthorization("late-code", authorization.state()));
        assertNull(store.getToken(ISSUER, RESOURCE));
        assertFalse(requests.stream().anyMatch(request -> request.uri().getPath().endsWith("/token")));
        var fresh = owner.beginAuthorization();
        owner.completeAuthorization("fresh-code", fresh.state());
        assertEquals("access-token", store.getToken(ISSUER, RESOURCE).accessToken());
    }

    @Test
    void disconnectWaitsForAnotherInstancesInFlightCallback() throws Exception {
        var requests = java.util.Collections.synchronizedList(new ArrayList<HttpRequest>());
        var started = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var disconnectStarted = new java.util.concurrent.CountDownLatch(1);
        var callbackThread = new java.util.concurrent.atomic.AtomicReference<Thread>();
        var store = spy(new InMemoryKindeAgentStore());
        var http = mockClient(requests, false, request -> {
            if (request.uri().getPath().endsWith("/token")) {
                callbackThread.set(Thread.currentThread());
                started.countDown();
                if (!release.await(5, TimeUnit.SECONDS)) {
                    throw new IOException("callback test timed out");
                }
            }
            return null;
        });
        var owner = dcrClient(http, store);
        var other = dcrClient(http, store);
        var authorization = owner.beginAuthorization();
        other.getStoredToken();
        doAnswer(invocation -> {
            if (started.getCount() == 0 && Thread.currentThread() != callbackThread.get()) {
                disconnectStarted.countDown();
            }
            return invocation.callRealMethod();
        }).when(store).withRefreshLock(org.mockito.ArgumentMatchers.eq(ISSUER),
                org.mockito.ArgumentMatchers.eq(RESOURCE), any());
        var executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var callback = executor.submit(() -> owner.completeAuthorization("code", authorization.state()));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            var disconnect = executor.submit(() -> { other.disconnect(); return null; });
            assertTrue(disconnectStarted.await(5, TimeUnit.SECONDS));
            release.countDown();
            callback.get(5, TimeUnit.SECONDS);
            disconnect.get(5, TimeUnit.SECONDS);
            assertNull(store.getToken(ISSUER, RESOURCE));
            assertTrue(requests.stream().anyMatch(request -> request.uri().getPath().endsWith("/revoke")));
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void disconnectPreventsAnInFlightDcrRegistrationFromBeingPersisted() throws Exception {
        var requests = java.util.Collections.synchronizedList(new ArrayList<HttpRequest>());
        var registerStarted = new java.util.concurrent.CountDownLatch(1);
        var releaseRegistration = new java.util.concurrent.CountDownLatch(1);
        var store = new InMemoryKindeAgentStore();
        var http = mockClient(requests, false, request -> {
            if (request.uri().getPath().endsWith("/register")) {
                registerStarted.countDown();
                if (!releaseRegistration.await(5, TimeUnit.SECONDS)) {
                    throw new IOException("registration test timed out");
                }
            }
            return null;
        });
        var client = dcrClient(http, store);
        client.getStoredToken();
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var authorization = executor.submit(() -> client.beginAuthorization());
            assertTrue(registerStarted.await(5, TimeUnit.SECONDS));

            client.disconnect(true);
            assertNull(store.getRegistration(ISSUER, "http://127.0.0.1:53682/callback"));

            releaseRegistration.countDown();
            var failure = assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> authorization.get(5, TimeUnit.SECONDS));
            assertTrue(failure.getCause() instanceof IllegalStateException);
            assertNull(store.getRegistration(ISSUER, "http://127.0.0.1:53682/callback"));
        } finally {
            releaseRegistration.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void forgettingRegistrationFencesInFlightRegistrationForAnotherResource() throws Exception {
        String otherResource = "https://api.example.com/other";
        String redirect = "http://127.0.0.1:53682/callback";
        var requests = java.util.Collections.synchronizedList(new ArrayList<HttpRequest>());
        var registerStarted = new java.util.concurrent.CountDownLatch(1);
        var releaseRegistration = new java.util.concurrent.CountDownLatch(1);
        var registrations = new java.util.concurrent.atomic.AtomicInteger();
        var store = new InMemoryKindeAgentStore();
        var http = mockClient(requests, false, request -> {
            if (request.uri().getPath().equals("/.well-known/oauth-protected-resource/other")) {
                return response(200, "{\"resource\":\"" + otherResource
                        + "\",\"authorization_servers\":[\"" + ISSUER + "\"]}");
            }
            if (request.uri().getPath().endsWith("/register")) {
                if (registrations.incrementAndGet() == 1) {
                    registerStarted.countDown();
                    if (!releaseRegistration.await(5, TimeUnit.SECONDS)) {
                        throw new IOException("registration test timed out");
                    }
                    return response(201, "{\"client_id\":\"old-client\"}");
                }
                return response(201, "{\"client_id\":\"new-client\"}");
            }
            return null;
        });
        var owner = dcrClient(http, store);
        var other = new KindeAgentClient(KindeAgentClientOptions.builder()
                .resourceUrl(otherResource).redirectUri(redirect).build(), http, store);
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var oldAuthorization = executor.submit(() -> owner.beginAuthorization());
            assertTrue(registerStarted.await(5, TimeUnit.SECONDS));
            other.disconnect(true);
            var fresh = other.beginAuthorization();
            assertTrue(fresh.authorizationUrl().contains("client_id=new-client"));
            releaseRegistration.countDown();
            var failure = assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> oldAuthorization.get(5, TimeUnit.SECONDS));
            assertTrue(failure.getCause() instanceof IllegalStateException);
            assertEquals("new-client", store.getRegistration(ISSUER, redirect).clientId());
        } finally {
            releaseRegistration.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void disconnectForgetsOnlyTheRegistrationItObserved() throws Exception {
        String redirect = "http://127.0.0.1:53682/callback";
        var store = spy(new InMemoryKindeAgentStore());
        var client = authorizedClient(mockClient(new ArrayList<>(), false), store);
        var previous = store.getRegistration(ISSUER, redirect);
        var replacement = new KindeAgentRegistration("new-client", "new-secret", "client_secret_basic", 0);
        doAnswer(invocation -> {
            store.saveRegistration(ISSUER, redirect, replacement);
            return invocation.callRealMethod();
        }).when(store).deleteRegistrationIfUnchanged(ISSUER, redirect, previous);

        client.disconnect(true);

        assertEquals(replacement, store.getRegistration(ISSUER, redirect));
    }

    @Test
    void forgetWaitsForRegistrationRenewalOnAnotherResource() throws Exception {
        String otherResource = "https://api.example.com/other";
        String redirect = "http://127.0.0.1:53682/callback";
        var requests = java.util.Collections.synchronizedList(new ArrayList<HttpRequest>());
        var renewalStarted = new java.util.concurrent.CountDownLatch(1);
        var releaseRenewal = new java.util.concurrent.CountDownLatch(1);
        var forgetStarted = new java.util.concurrent.CountDownLatch(1);
        var renewalThread = new java.util.concurrent.atomic.AtomicReference<Thread>();
        var registrationCount = new java.util.concurrent.atomic.AtomicInteger();
        var store = spy(new InMemoryKindeAgentStore());
        var http = mockClient(requests, false, request -> {
            if (request.uri().getPath().equals("/.well-known/oauth-protected-resource/other")) {
                return response(200, "{\"resource\":\"" + otherResource
                        + "\",\"authorization_servers\":[\"" + ISSUER + "\"]}");
            }
            if (isRefresh(request)) {
                return response(401, "{\"error\":\"invalid_client\"}");
            }
            if (request.uri().getPath().endsWith("/register") && registrationCount.incrementAndGet() == 2) {
                renewalThread.set(Thread.currentThread());
                renewalStarted.countDown();
                if (!releaseRenewal.await(5, TimeUnit.SECONDS)) {
                    throw new IOException("renewal test timed out");
                }
            }
            return null;
        });
        var owner = authorizedClient(http, store);
        var other = new KindeAgentClient(KindeAgentClientOptions.builder()
                .resourceUrl(otherResource).redirectUri(redirect).build(), http, store);
        other.getStoredToken();
        doAnswer(invocation -> {
            if (renewalStarted.getCount() == 0 && Thread.currentThread() != renewalThread.get()) {
                forgetStarted.countDown();
            }
            return invocation.callRealMethod();
        }).when(store).withRegistrationLock(org.mockito.ArgumentMatchers.eq(ISSUER),
                org.mockito.ArgumentMatchers.eq(redirect), any());
        var executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var renewal = executor.submit(owner::refresh);
            assertTrue(renewalStarted.await(5, TimeUnit.SECONDS));
            var forget = executor.submit(() -> { other.disconnect(true); return null; });
            assertTrue(forgetStarted.await(5, TimeUnit.SECONDS));
            releaseRenewal.countDown();
            var failure = assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> renewal.get(5, TimeUnit.SECONDS));
            assertTrue(failure.getCause() instanceof KindeAgentAuthorizationRequiredException);
            forget.get(5, TimeUnit.SECONDS);
            assertNull(store.getRegistration(ISSUER, redirect));
        } finally {
            releaseRenewal.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void discoveryCancelsTheResourceProbeBodyBeforeFetchingMetadata() throws Exception {
        HttpClient http = mock(HttpClient.class);
        when(http.followRedirects()).thenReturn(HttpClient.Redirect.NEVER);
        var probeCancelled = new AtomicBoolean();
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenAnswer(invocation -> {
            HttpResponse.BodyHandler<Object> handler = invocation.getArgument(1);
            HttpResponse.ResponseInfo info = mock(HttpResponse.ResponseInfo.class);
            when(info.statusCode()).thenReturn(404);
            when(info.headers()).thenReturn(HttpHeaders.of(Map.of(), (name, value) -> true));
            HttpResponse.BodySubscriber<Object> subscriber = handler.apply(info);
            subscriber.onSubscribe(new Flow.Subscription() {
                @Override
                public void request(long count) {}

                @Override
                public void cancel() {
                    probeCancelled.set(true);
                }
            });
            return response(404, "");
        });
        when(http.sendAsync(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenAnswer(invocation -> {
            HttpRequest request = invocation.getArgument(0);
            String body = request.uri().toString().equals(AS_METADATA)
                    ? """
                            {"issuer":"%s","authorization_endpoint":"%s/authorize",
                             "token_endpoint":"%s/token","registration_endpoint":"%s/register",
                             "code_challenge_methods_supported":["S256"],
                             "client_id_metadata_document_supported":true}
                            """.formatted(ISSUER, ISSUER, ISSUER, ISSUER)
                    : """
                            {"resource":"%s","authorization_servers":["%s"]}
                            """.formatted(RESOURCE, ISSUER);
            return CompletableFuture.completedFuture(response(200, body));
        });
        var client = new KindeAgentClient(
                KindeAgentClientOptions.builder()
                        .resourceUrl(RESOURCE)
                        .clientMetadataUrl("https://agent.example.com/oauth/client.json")
                        .redirectUri("https://agent.example.com/oauth/callback")
                        .build(),
                http,
                new InMemoryKindeAgentStore());

        client.beginAuthorization();

        assertTrue(probeCancelled.get());
    }

    @Test
    void authorizationServerDiscoveryCancelsAnIncompleteResponseBodyAtTheDeadline() throws Exception {
        HttpClient http = mock(HttpClient.class);
        when(http.followRedirects()).thenReturn(HttpClient.Redirect.NEVER);
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenAnswer(invocation -> response(404, ""));
        var exchanges = new ArrayList<CompletableFuture<HttpResponse<String>>>();
        when(http.sendAsync(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenAnswer(invocation -> {
            var exchange = new CompletableFuture<HttpResponse<String>>();
            exchanges.add(exchange);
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
        var client = new KindeAgentClient(
                KindeAgentClientOptions.builder()
                        .resourceUrl(RESOURCE)
                        .redirectUri("http://127.0.0.1:53682/callback")
                        .requestTimeout(java.time.Duration.ofMillis(50))
                        .build(),
                http,
                new InMemoryKindeAgentStore());

        assertThrows(IOException.class, client::beginAuthorization);
        assertFalse(exchanges.isEmpty());
        assertTrue(exchanges.stream().allMatch(CompletableFuture::isCancelled));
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
        client.retryPendingRevocations();
        client.disconnect();
        assertEquals(2, requests.stream().filter(r -> r.uri().getPath().endsWith("/revoke")).count());
    }

    @Test
    void disconnectKeepsRevocationRetryableWhenMetadataOmitsTheEndpoint() throws Exception {
        List<HttpRequest> requests = new ArrayList<>();
        var http = mockClient(requests, false, request -> request.uri().toString().equals(AS_METADATA)
                ? response(200, """
                        {"issuer":"%s","authorization_endpoint":"%s/authorize",
                         "token_endpoint":"%s/token","registration_endpoint":"%s/register",
                         "code_challenge_methods_supported":["S256"]}
                        """.formatted(ISSUER, ISSUER, ISSUER, ISSUER))
                : null);
        var client = authorizedClient(http, new InMemoryKindeAgentStore());

        assertThrows(IOException.class, client::disconnect);
        assertNull(client.getStoredToken());
        assertThrows(IOException.class, client::retryPendingRevocations);
        assertEquals(0, requests.stream().filter(r -> r.uri().getPath().endsWith("/revoke")).count());
    }

    @Test
    void retryingRevocationDoesNotDisconnectOrInvalidateNewAuthorization() throws Exception {
        List<HttpRequest> requests = new ArrayList<>();
        var store = new InMemoryKindeAgentStore();
        var client = authorizedClient(mockClient(requests, false, request -> {
            if (request.uri().getPath().endsWith("/revoke")
                    && requests.stream().filter(r -> r.uri().getPath().endsWith("/revoke")).count() <= 2) {
                return response(503, "{}");
            }
            if (request.uri().getPath().endsWith("/token") && body(request).contains("code=new-code")) {
                return response(200, "{\"access_token\":\"new-access\",\"refresh_token\":\"new-refresh\","
                        + "\"expires_in\":3600}");
            }
            return null;
        }), store);
        assertThrows(IOException.class, client::disconnect);
        var fresh = client.beginAuthorization();
        client.completeAuthorization("new-code", fresh.state());
        var pending = client.beginAuthorization();

        assertThrows(IOException.class, client::retryPendingRevocations);
        assertEquals("new-access", store.getToken(ISSUER, RESOURCE).accessToken());
        client.retryPendingRevocations();
        assertEquals("new-access", store.getToken(ISSUER, RESOURCE).accessToken());
        client.completeAuthorization("new-code", pending.state());
        assertEquals("new-access", store.getToken(ISSUER, RESOURCE).accessToken());
        assertEquals(3, requests.stream().filter(r -> r.uri().getPath().endsWith("/revoke")).count());
    }

    @Test
    void disconnectAttemptsLaterRevocationsWhenEarlierOneKeepsFailing() throws Exception {
        List<HttpRequest> requests = new ArrayList<>();
        var store = new InMemoryKindeAgentStore();
        var client = authorizedClient(mockClient(requests, false, request -> {
            if (request.uri().getPath().endsWith("/revoke") && body(request).contains("refresh-token")) {
                return response(503, "{}");
            }
            return null;
        }), store);
        assertThrows(IOException.class, client::disconnect);
        store.saveToken(ISSUER, RESOURCE, new KindeAgentToken("second", "second-refresh",
                java.time.Instant.now().plusSeconds(120).getEpochSecond(), "offline",
                "dcr-client", "agent-secret", "client_secret_basic"));
        assertThrows(IOException.class, client::disconnect);
        assertEquals(3, requests.stream().filter(r -> r.uri().getPath().endsWith("/revoke")).count());
        assertNull(client.getStoredToken());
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
    void expiredNonRefreshableTokenDoesNotHideAConcurrentReplacement() throws Exception {
        var store = spy(new InMemoryKindeAgentStore());
        var client = dcrClient(mockClient(new ArrayList<>(), false), store);
        var expired = new KindeAgentToken("old", null, 1, "offline", "agent", null, "none");
        var replacement = new KindeAgentToken("new", null, java.time.Instant.now().plusSeconds(120).getEpochSecond(),
                "offline", "agent", null, "none");
        store.saveToken(ISSUER, RESOURCE, expired);
        doAnswer(invocation -> {
            store.saveToken(ISSUER, RESOURCE, replacement);
            return false;
        }).when(store).deleteTokenIfUnchanged(ISSUER, RESOURCE, expired);
        assertEquals(replacement, client.getAccessToken());
    }

    @Test
    void unauthorizedNonRefreshableTokenRetriesConcurrentReplacement() throws Exception {
        var store = spy(new InMemoryKindeAgentStore());
        var client = dcrClient(mockClient(new ArrayList<>(), false), store);
        var old = new KindeAgentToken("old", null, 1, "offline", "agent", null, "none");
        var replacement = new KindeAgentToken("new", null, java.time.Instant.now().plusSeconds(120).getEpochSecond(),
                "offline", "agent", null, "none");
        store.saveToken(ISSUER, RESOURCE, old);
        doAnswer(invocation -> {
            store.saveToken(ISSUER, RESOURCE, replacement);
            return false;
        }).when(store).deleteTokenIfUnchanged(ISSUER, RESOURCE, old);
        assertTrue(client.recoverFromUnauthorized("old", List.of()));
        assertEquals(replacement, client.getStoredToken());
    }

    @Test
    void rejectsAutomaticRedirectsBeforeSendingAnAuthenticatedRequest() throws Exception {
        var http = mockClient(new ArrayList<>(), false);
        when(http.followRedirects()).thenReturn(HttpClient.Redirect.NORMAL);
        var client = dcrClient(http, new InMemoryKindeAgentStore());
        assertThrows(IllegalStateException.class, () -> client.fetch(
                HttpRequest.newBuilder(URI.create(RESOURCE)).build(), HttpResponse.BodyHandlers.ofString()));
    }

    @Test
    void failedHintFallsBackToWellKnownResourceMetadata() throws Exception {
        var requests = new ArrayList<HttpRequest>();
        String hint = "https://api.example.com/hint";
        var http = mockClient(requests, false, request -> {
            if (request.uri().toString().equals(RESOURCE)) {
                return response(401, "", "Bearer resource_metadata=\"" + hint + "\"");
            }
            if (request.uri().toString().equals(hint)) {
                throw new IOException("unavailable");
            }
            return null;
        });
        dcrClient(http, new InMemoryKindeAgentStore()).beginAuthorization();
        var urls = requests.stream().map(r -> r.uri().toString()).toList();
        int hinted = urls.indexOf(hint);
        assertTrue(hinted >= 0);
        assertTrue(urls.indexOf("https://api.example.com/.well-known/oauth-protected-resource/mcp") > hinted);
    }

    @Test
    void invalidJsonAtPathSuffixedMetadataContinuesToTheNextCandidate() throws Exception {
        List<HttpRequest> requests = new ArrayList<>();
        String nextCandidate =
                "https://tenant.kinde.com/.well-known/openid-configuration/oauth2/agents/app-id";
        var http = mockClient(requests, false, request -> {
            if (request.uri().toString().equals(AS_METADATA)) {
                return response(200, "<html>catch-all</html>");
            }
            if (request.uri().toString().equals(nextCandidate)) {
                return response(200, """
                        {"issuer":"%s","authorization_endpoint":"%s/authorize",
                         "token_endpoint":"%s/token","registration_endpoint":"%s/register",
                         "code_challenge_methods_supported":["S256"]}
                        """.formatted(ISSUER, ISSUER, ISSUER, ISSUER));
            }
            return null;
        });
        var client = dcrClient(http, new InMemoryKindeAgentStore());

        assertTrue(client.beginAuthorization().authorizationUrl().contains("/authorize"));
        assertTrue(requests.stream().anyMatch(r -> r.uri().toString().equals(nextCandidate)));
    }

    @Test
    void invalidJsonAtHintFallsBackToWellKnownMetadata() throws Exception {
        var requests = new ArrayList<HttpRequest>();
        String hint = "https://api.example.com/hint";
        var http = mockClient(requests, false, request -> {
            if (request.uri().toString().equals(RESOURCE)) {
                return response(401, "", "Bearer resource_metadata=\"" + hint + "\"");
            }
            return request.uri().toString().equals(hint) ? response(200, "<html>login</html>") : null;
        });
        dcrClient(http, new InMemoryKindeAgentStore()).beginAuthorization();
        var urls = requests.stream().map(r -> r.uri().toString()).toList();
        assertTrue(urls.indexOf(hint) >= 0);
        assertTrue(urls.indexOf("https://api.example.com/.well-known/oauth-protected-resource/mcp")
                > urls.indexOf(hint));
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
    void invalidClientWithReplacementRegistrationDiscardsOnlyTheRejectedToken() throws Exception {
        var store = new InMemoryKindeAgentStore();
        var client = authorizedClient(mockClient(new ArrayList<>(), false, request ->
                isRefresh(request) ? response(401, "{\"error\":\"invalid_client\"}") : null), store);
        var replacement = new KindeAgentRegistration("replacement-client", "replacement-secret",
                "client_secret_basic", 0);
        store.saveRegistration(ISSUER, "http://127.0.0.1:53682/callback", replacement);

        assertThrows(KindeAgentAuthorizationRequiredException.class, client::refresh);

        assertNull(client.getStoredToken());
        assertEquals(replacement, store.getRegistration(ISSUER, "http://127.0.0.1:53682/callback"));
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
    void refreshDoesNotDeleteAConcurrentlyReplacedRegistration() throws Exception {
        var store = spy(new InMemoryKindeAgentStore());
        var client = authorizedClient(mockClient(new ArrayList<>(), false, request ->
                isRefresh(request) ? response(401, "{\"error\":\"invalid_client\"}") : null), store);
        var previous = store.getRegistration(ISSUER, "http://127.0.0.1:53682/callback");
        var replacement = new KindeAgentRegistration("new-client", "new-secret", "client_secret_basic", 0);
        doAnswer(invocation -> {
            store.saveRegistration(ISSUER, "http://127.0.0.1:53682/callback", replacement);
            return false;
        }).when(store).deleteRegistrationIfUnchanged(ISSUER, "http://127.0.0.1:53682/callback", previous);
        assertThrows(KindeAgentAuthorizationRequiredException.class, client::refresh);
        assertEquals(replacement, store.getRegistration(ISSUER, "http://127.0.0.1:53682/callback"));
    }

    @Test
    void refreshReturnsNewGrantWhenRegistrationWasConcurrentlyReplaced() throws Exception {
        var store = spy(new InMemoryKindeAgentStore());
        var client = authorizedClient(mockClient(new ArrayList<>(), false, request ->
                isRefresh(request) ? response(401, "{\"error\":\"invalid_client\"}") : null), store);
        var previous = store.getRegistration(ISSUER, "http://127.0.0.1:53682/callback");
        var replacement = new KindeAgentToken("new", "new-refresh",
                java.time.Instant.now().plusSeconds(120).getEpochSecond(), "offline", "new-client", null, "none");
        doAnswer(invocation -> {
            store.saveToken(ISSUER, RESOURCE, replacement);
            return false;
        }).when(store).deleteRegistrationIfUnchanged(ISSUER, "http://127.0.0.1:53682/callback", previous);
        assertEquals(replacement, client.refresh());
    }

    @Test
    void rejectsRedirectingClientForOAuthTokenExchangeAndRevocation() throws Exception {
        var requests = new ArrayList<HttpRequest>();
        var http = mockClient(requests, false);
        var client = dcrClient(http, new InMemoryKindeAgentStore());
        var state = client.beginAuthorization().state();
        when(http.followRedirects()).thenReturn(HttpClient.Redirect.ALWAYS);
        assertThrows(IllegalStateException.class, () -> client.completeAuthorization("code", state));
        assertFalse(requests.stream().anyMatch(r -> r.uri().getPath().endsWith("/token")));

        when(http.followRedirects()).thenReturn(HttpClient.Redirect.NEVER);
        var authorized = authorizedClient(http, new InMemoryKindeAgentStore());
        when(http.followRedirects()).thenReturn(HttpClient.Redirect.NORMAL);
        assertThrows(IllegalStateException.class, authorized::refresh);
        assertThrows(IllegalStateException.class, authorized::disconnect);
        assertFalse(requests.stream().anyMatch(r -> r.uri().getPath().endsWith("/revoke")));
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
    void tokenResponseUsesJwtExpirationWhenExpiresInIsMissing() throws Exception {
        long expiration = java.time.Instant.now().plusSeconds(600).getEpochSecond();
        var client = authorizedClient(mockClient(new ArrayList<>(), false, request ->
                request.uri().getPath().endsWith("/token")
                        ? response(200, "{\"access_token\":\"" + jwtWithExpiration(expiration)
                                + "\",\"refresh_token\":\"refresh-token\"}")
                        : null), new InMemoryKindeAgentStore());

        assertEquals(expiration, client.getStoredToken().expiresAt());
    }

    @Test
    void tokenResponseWithoutExpiresInOrJwtExpirationFailsClearly() throws Exception {
        var store = new InMemoryKindeAgentStore();
        var client = dcrClient(mockClient(new ArrayList<>(), false, request ->
                request.uri().getPath().endsWith("/token")
                        ? response(200, "{\"access_token\":\"opaque-token\"}") : null), store);
        var authorization = client.beginAuthorization();

        IOException exception = assertThrows(
                IOException.class, () -> client.completeAuthorization("auth-code", authorization.state()));

        assertTrue(exception.getMessage().contains("expires_in"));
        assertNull(store.getToken(ISSUER, RESOURCE));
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
    void clientOptionsRequireTheSameCimdDocumentUrlAsTheDocument() {
        for (String url : List.of("https://agent.example.com", "https://agent.example.com/",
                "https://agent.example.com/?query=1", "http://agent.example.com/client.json")) {
            assertThrows(IllegalArgumentException.class, () -> KindeAgentClientOptions.builder()
                    .resourceUrl(RESOURCE).clientMetadataUrl(url)
                    .redirectUri("https://agent.example.com/callback").build(), url);
        }
        String documentUrl = "https://agent.example.com/client.json";
        assertEquals(documentUrl, KindeAgentClientOptions.builder().resourceUrl(RESOURCE)
                .clientMetadataUrl(documentUrl).redirectUri("https://agent.example.com/callback")
                .build().getClientMetadataUrl());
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
            return response(404, "");
        });
        when(httpClient.sendAsync(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenAnswer(invocation -> {
            HttpRequest request = invocation.getArgument(0);
            requests.add(request);
            return CompletableFuture.completedFuture(response(200, """
                    {"resource":"https://api.example.com/mcp",
                     "authorization_servers":["http://attacker.example"]}
                    """));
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
    void fetchRecoversWhenRejectedResponseBodyIsTruncated() throws Exception {
        var requests = new ArrayList<HttpRequest>();
        var http = mockClient(requests, false);
        var client = authorizedClient(http, new InMemoryKindeAgentStore());
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        try (var socket = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
            try {
                var server = executor.submit(() -> {
                    try (var connection = socket.accept()) {
                        var reader = new java.io.BufferedReader(new java.io.InputStreamReader(
                                connection.getInputStream(), StandardCharsets.US_ASCII));
                        while (!reader.readLine().isEmpty()) {}
                        connection.getOutputStream().write(("HTTP/1.1 401 Unauthorized\r\n"
                                + "WWW-Authenticate: Bearer error=\"invalid_token\"\r\n"
                                + "Content-Length: 100\r\nConnection: close\r\n\r\nshort")
                                .getBytes(StandardCharsets.US_ASCII));
                    }
                    return null;
                });
                doAnswer(invocation -> {
                    HttpRequest request = invocation.getArgument(0);
                    if (isRefresh(request)) {
                        return response(200, "{\"access_token\":\"refreshed-access-token\",\"expires_in\":3600}");
                    }
                    if (calls.getAndIncrement() == 0) {
                        HttpResponse.BodyHandler<String> handler = invocation.getArgument(1);
                        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                                URI.create("http://127.0.0.1:" + socket.getLocalPort())).build(), handler);
                    }
                    return response(200, "ok");
                }).when(http).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
                assertEquals(200, client.fetch(HttpRequest.newBuilder(URI.create(RESOURCE)).build(),
                        HttpResponse.BodyHandlers.ofString()).statusCode());
                assertEquals(2, calls.get());
                server.get(5, java.util.concurrent.TimeUnit.SECONDS);
            } finally {
                executor.shutdownNow();
            }
        }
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
    void concurrentRefreshesShareTheRotatedToken() throws Exception {
        var requests = java.util.Collections.synchronizedList(new ArrayList<HttpRequest>());
        var started = new java.util.concurrent.CountDownLatch(1);
        var secondRead = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var firstThread = new java.util.concurrent.atomic.AtomicReference<Thread>();
        var store = spy(new InMemoryKindeAgentStore());
        var http = mockClient(requests, false, request -> {
            if (isRefresh(request)) {
                firstThread.set(Thread.currentThread());
                started.countDown();
                if (!release.await(5, java.util.concurrent.TimeUnit.SECONDS)) {
                    throw new IOException("refresh test timed out");
                }
            }
            return null;
        });
        var first = authorizedClient(http, store);
        var second = dcrClient(http, store);
        second.getStoredToken();
        doAnswer(invocation -> {
            var token = invocation.callRealMethod();
            if (started.getCount() == 0 && Thread.currentThread() != firstThread.get()) {
                secondRead.countDown();
            }
            return token;
        }).when(store).getToken(ISSUER, RESOURCE);
        var executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var one = executor.submit(first::refresh);
            assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS));
            var two = executor.submit(second::refresh);
            assertTrue(secondRead.await(5, java.util.concurrent.TimeUnit.SECONDS));
            release.countDown();
            assertEquals(one.get(5, java.util.concurrent.TimeUnit.SECONDS),
                    two.get(5, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(1, requests.stream().filter(KindeAgentClientTest::isRefreshQuietly).count());
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void disconnectWaitsForRefreshAndRevokesTheRotatedGrant() throws Exception {
        var requests = java.util.Collections.synchronizedList(new ArrayList<HttpRequest>());
        var started = new java.util.concurrent.CountDownLatch(1);
        var disconnectStarted = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var refreshThread = new java.util.concurrent.atomic.AtomicReference<Thread>();
        var store = spy(new InMemoryKindeAgentStore());
        var http = mockClient(requests, false, request -> {
            if (isRefresh(request)) {
                refreshThread.set(Thread.currentThread());
                started.countDown();
                if (!release.await(5, java.util.concurrent.TimeUnit.SECONDS)) {
                    throw new IOException("refresh test timed out");
                }
                return response(200, "{\"access_token\":\"rotated\",\"refresh_token\":\"rotated-refresh\",\"expires_in\":3600}");
            }
            return null;
        });
        var first = authorizedClient(http, store);
        var second = dcrClient(http, store);
        second.getStoredToken();
        doAnswer(invocation -> {
            if (started.getCount() == 0 && Thread.currentThread() != refreshThread.get()) {
                disconnectStarted.countDown();
            }
            return invocation.callRealMethod();
        }).when(store).withRefreshLock(org.mockito.ArgumentMatchers.eq(ISSUER),
                org.mockito.ArgumentMatchers.eq(RESOURCE), any());
        var executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var refreshed = executor.submit(first::refresh);
            assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS));
            var disconnect = executor.submit(() -> { second.disconnect(); return null; });
            assertTrue(disconnectStarted.await(5, java.util.concurrent.TimeUnit.SECONDS));
            release.countDown();
            refreshed.get(5, java.util.concurrent.TimeUnit.SECONDS);
            disconnect.get(5, java.util.concurrent.TimeUnit.SECONDS);
            var revoke = requests.stream().filter(r -> r.uri().getPath().endsWith("/revoke")).findFirst().orElseThrow();
            assertTrue(body(revoke).contains("rotated-refresh"));
            assertNull(store.getToken(ISSUER, RESOURCE));
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void refreshLocksDoNotBlockDifferentResources() throws Exception {
        var store = new InMemoryKindeAgentStore();
        var started = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> store.withRefreshLock(ISSUER, RESOURCE, () -> {
                started.countDown();
                if (!release.await(5, java.util.concurrent.TimeUnit.SECONDS)) {
                    throw new IOException("lock test timed out");
                }
                return null;
            }));
            assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS));
            var second = executor.submit(() -> store.withRefreshLock(ISSUER, RESOURCE + "/other", () -> null));
            second.get(3, java.util.concurrent.TimeUnit.SECONDS);
            release.countDown();
            first.get(5, java.util.concurrent.TimeUnit.SECONDS);
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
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
        when(client.followRedirects()).thenReturn(HttpClient.Redirect.NEVER);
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
        when(client.sendAsync(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenAnswer(invocation -> {
            HttpRequest request = invocation.getArgument(0);
            HttpResponse.BodyHandler<Object> handler = invocation.getArgument(1);
            return CompletableFuture.supplyAsync(() -> {
                try {
                    return client.send(request, handler);
                } catch (IOException | InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new CompletionException(exception);
                }
            });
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

    private static String jwtWithExpiration(long expiration) {
        var encoder = java.util.Base64.getUrlEncoder().withoutPadding();
        String header = encoder.encodeToString("{\"alg\":\"RS256\",\"typ\":\"JWT\"}"
                .getBytes(StandardCharsets.UTF_8));
        String payload = encoder.encodeToString(("{\"exp\":" + expiration + "}")
                .getBytes(StandardCharsets.UTF_8));
        String signature = encoder.encodeToString("signature".getBytes(StandardCharsets.UTF_8));
        return header + "." + payload + "." + signature;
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
