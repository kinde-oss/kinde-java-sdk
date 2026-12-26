package com.kinde.agents.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * OAuth agent client for one configured resource.
 *
 * <p>Pending state and PKCE verifiers are kept in this instance until the callback is consumed. In a
 * multi-instance deployment, route each authorization callback to the same instance that started it.
 */
public final class KindeAgentClient {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Duration PENDING_AUTHORIZATION_TTL = Duration.ofMinutes(10);
    private static final Duration METADATA_CACHE_TTL = Duration.ofMinutes(5);

    private final KindeAgentClientOptions options;
    private final HttpClient httpClient;
    private final KindeAgentStore store;
    private final ConcurrentMap<String, PendingAuthorization> pendingAuthorizations = new ConcurrentHashMap<>();
    private long pendingAuthorizationGeneration;
    private final ConcurrentMap<String, CachedAuthorizationServer> authorizationServers = new ConcurrentHashMap<>();
    private final List<PendingRevocation> pendingRevocations = new ArrayList<>();
    private String issuer;
    private volatile String resourceMetadataUrl;

    public KindeAgentClient(
            KindeAgentClientOptions options,
            HttpClient httpClient,
            KindeAgentStore store) {
        this.options = Objects.requireNonNull(options, "options");
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.store = Objects.requireNonNull(store, "store");
    }

    public KindeAgentAuthorizationRequest beginAuthorization() throws IOException, InterruptedException {
        return beginAuthorization(List.of());
    }

    /**
     * Starts authorization, requesting the configured scopes plus {@code additionalScopes} (for example the
     * scopes from {@link KindeAgentAuthorizationRequiredException#getRequiredScopes()} after a step-up challenge).
     */
    public KindeAgentAuthorizationRequest beginAuthorization(Collection<String> additionalScopes)
            throws IOException, InterruptedException {
        Instant now = Instant.now();
        long generation;
        synchronized (this) {
            pendingAuthorizations.entrySet().removeIf(entry ->
                    entry.getValue().createdAt().plus(PENDING_AUTHORIZATION_TTL).isBefore(now));
            generation = pendingAuthorizationGeneration;
        }
        KindeProtectedResource resource = discoverProtectedResource();
        long disconnectGeneration = store.getDisconnectGeneration(resource.issuer(), options.getResourceUrl());
        AuthorizationServer authorizationServer = discoverAuthorizationServer(resource.issuer());
        ClientIdentity identity = chooseClient(authorizationServer, generation);

        byte[] verifierBytes = randomBytes(32);
        String verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(verifierBytes);
        String challenge = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(sha256(verifier.getBytes(StandardCharsets.US_ASCII)));
        String state = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(32));

        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put("response_type", "code");
        parameters.put("client_id", identity.clientId());
        parameters.put("redirect_uri", options.getRedirectUri());
        Set<String> scopes = new LinkedHashSet<>(options.getScopes());
        KindeAgentClientOptions.addScopes(scopes, additionalScopes);
        parameters.put("scope", String.join(" ", scopes));
        parameters.put("state", state);
        parameters.put("code_challenge", challenge);
        parameters.put("code_challenge_method", "S256");
        parameters.put("resource", options.getResourceUrl());
        synchronized (this) {
            if (generation != pendingAuthorizationGeneration) {
                throw new IllegalStateException("Pending authorization was invalidated by disconnect");
            }
            pendingAuthorizations.put(state, new PendingAuthorization(
                    state, verifier, identity, authorizationServer, options.getRedirectUri(), now,
                    disconnectGeneration));
        }
        String separator = authorizationServer.authorizationEndpoint().contains("?") ? "&" : "?";
        return new KindeAgentAuthorizationRequest(
                authorizationServer.authorizationEndpoint() + separator + encode(parameters), state);
    }

    public KindeAgentToken completeAuthorization(String code, String returnedState)
            throws IOException, InterruptedException {
        return completeAuthorization(code, returnedState, null);
    }

    public synchronized KindeAgentToken completeAuthorization(String code, String returnedState, String responseIssuer)
            throws IOException, InterruptedException {
        requireNoRedirects();
        PendingAuthorization pending = returnedState == null ? null : pendingAuthorizations.remove(returnedState);
        if (pending == null || pending.createdAt().plus(PENDING_AUTHORIZATION_TTL).isBefore(Instant.now())
                || !MessageDigest.isEqual(
                        pending.state().getBytes(StandardCharsets.UTF_8),
                        returnedState.getBytes(StandardCharsets.UTF_8))) {
            throw new IllegalArgumentException("OAuth state is missing, invalid, or already used");
        }
        if ((responseIssuer != null || pending.authorizationServer().authorizationResponseIssuerSupported())
                && !pending.authorizationServer().issuer().equals(responseIssuer)) {
            throw new IllegalArgumentException("Authorization response issuer does not match discovery metadata");
        }
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("Authorization code is required");
        }

        return store.withRefreshLock(pending.authorizationServer().issuer(), options.getResourceUrl(), () -> {
            if (pending.disconnectGeneration() != store.getDisconnectGeneration(
                    pending.authorizationServer().issuer(), options.getResourceUrl())) {
                throw new IllegalArgumentException("Pending authorization was invalidated by disconnect");
            }
            return exchangeAuthorization(code, pending);
        });
    }

    private KindeAgentToken exchangeAuthorization(String code, PendingAuthorization pending)
            throws IOException, InterruptedException {
        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put("grant_type", "authorization_code");
        parameters.put("code", code);
        parameters.put("redirect_uri", pending.redirectUri());
        parameters.put("code_verifier", pending.codeVerifier());
        parameters.put("client_id", pending.client().clientId());
        parameters.put("resource", options.getResourceUrl());
        if ("client_secret_post".equals(pending.client().authMethod())
                && pending.client().clientSecret() != null) {
            parameters.put("client_secret", pending.client().clientSecret());
        }
        HttpResponse<String> response = postForm(
                pending.authorizationServer().tokenEndpoint(),
                parameters,
                basicAuthorization(pending.client()));
        if (response.statusCode() >= 400 && "invalid_client".equals(oauthErrorCode(response.body()))
                && forgetRegistration(pending.authorizationServer().issuer(), pending.redirectUri(),
                        pending.client().clientId())) {
            throw new KindeAgentAuthorizationRequiredException(
                    "Dynamic client registration is no longer valid; begin authorization again");
        }
        JsonNode body = readSuccessfulResponse(response, "Token exchange");
        KindeAgentToken token = tokenFromResponse(body, pending.client());
        store.saveToken(pending.authorizationServer().issuer(), options.getResourceUrl(), token);
        this.issuer = pending.authorizationServer().issuer();
        return token;
    }

    public synchronized KindeAgentToken getAccessToken() throws IOException, InterruptedException {
        String issuer = tokenIssuer();
        KindeAgentToken token = store.getToken(issuer, options.getResourceUrl());
        if (token == null) {
            throw new KindeAgentAuthorizationRequiredException("No agent token is stored; begin authorization first");
        }
        if (!token.expiresSoon()) {
            return token;
        }
        if (token.refreshToken() == null || token.refreshToken().isBlank()) {
            if (token.expiresAt() > Instant.now().getEpochSecond()) {
                return token;
            }
            if (!store.deleteTokenIfUnchanged(issuer, options.getResourceUrl(), token)) {
                return getAccessToken();
            }
            throw new KindeAgentAuthorizationRequiredException(
                    "The stored token has expired and has no refresh token; begin authorization again");
        }
        return refresh(issuer, token);
    }

    /**
     * Sends {@code request} to the configured resource with the agent's bearer token. Refreshes the token
     * proactively, and once more if the resource answers {@code 401}.
     *
     * @throws KindeAgentAuthorizationRequiredException when the user must authorize again, including a
     *         {@code 403 insufficient_scope} step-up (see {@link KindeAgentAuthorizationRequiredException#getRequiredScopes()})
     * @throws IllegalArgumentException when the request targets anything other than the configured resource
     */
    public <T> HttpResponse<T> fetch(HttpRequest request, HttpResponse.BodyHandler<T> bodyHandler)
            throws IOException, InterruptedException {
        if (!resourceCovers(options.getResourceUrl(), request.uri())) {
            throw new IllegalArgumentException("Agent tokens are only sent to the configured resourceUrl");
        }
        requireNoRedirects();
        KindeAgentToken token = getAccessToken();
        HttpResponse.BodyHandler<T> resourceBodyHandler = info ->
                info.statusCode() == 401 || isStepUp(info.statusCode(), BearerChallenge.parse(
                        info.headers().allValues("WWW-Authenticate")))
                        ? cancelBody() : bodyHandler.apply(info);
        HttpResponse<T> response = httpClient.send(withBearer(request, token.accessToken()), resourceBodyHandler);
        if (response.statusCode() == 401
                && recoverFromUnauthorized(token.accessToken(), wwwAuthenticate(response))) {
            response = httpClient.send(withBearer(request, getAccessToken().accessToken()), resourceBodyHandler);
        }
        BearerChallenge challenge = BearerChallenge.parse(wwwAuthenticate(response));
        if (response.statusCode() == 401) {
            rememberChallenge(challenge);
            throw new KindeAgentAuthorizationRequiredException("The resource rejected the agent token");
        }
        if (isStepUp(response.statusCode(), challenge)) {
            throw stepUp(challenge);
        }
        return response;
    }

    private static <T> HttpResponse.BodySubscriber<T> cancelBody() {
        return new HttpResponse.BodySubscriber<>() {
            @Override
            public CompletionStage<T> getBody() {
                return CompletableFuture.completedFuture(null);
            }

            @Override
            public void onSubscribe(Flow.Subscription subscription) {
                subscription.cancel();
            }

            @Override
            public void onNext(List<ByteBuffer> items) {}

            @Override
            public void onError(Throwable error) {}

            @Override
            public void onComplete() {}
        };
    }

    /**
     * Handles a {@code 401} from the resource for a request sent with {@code rejectedAccessToken}: records the
     * challenge's {@code resource_metadata} and refreshes the token unless another caller already did.
     *
     * @return {@code true} when a newer token is stored and the request should be retried
     */
    public synchronized boolean recoverFromUnauthorized(String rejectedAccessToken, List<String> wwwAuthenticate)
            throws IOException, InterruptedException {
        rememberChallenge(BearerChallenge.parse(wwwAuthenticate));
        String issuer = tokenIssuer();
        KindeAgentToken current = store.getToken(issuer, options.getResourceUrl());
        if (current == null) {
            return false;
        }
        if (!current.accessToken().equals(rejectedAccessToken)) {
            return true;
        }
        if (current.refreshToken() == null || current.refreshToken().isBlank()) {
            if (store.deleteTokenIfUnchanged(issuer, options.getResourceUrl(), current)) {
                return false;
            }
            KindeAgentToken replacement = store.getToken(issuer, options.getResourceUrl());
            return replacement != null && !replacement.accessToken().equals(rejectedAccessToken)
                    && replacement.expiresAt() > Instant.now().getEpochSecond();
        }
        refresh(issuer, current);
        return true;
    }

    /** Returns the authorization needed for a bearer insufficient-scope challenge, or null for other challenges. */
    public KindeAgentAuthorizationRequiredException insufficientScope(List<String> wwwAuthenticate) {
        BearerChallenge challenge = BearerChallenge.parse(wwwAuthenticate);
        return isStepUp(403, challenge) ? stepUp(challenge) : null;
    }

    private static boolean isStepUp(int status, BearerChallenge challenge) {
        return status == 403 && challenge != null && "insufficient_scope".equals(challenge.error());
    }

    private KindeAgentAuthorizationRequiredException stepUp(BearerChallenge challenge) {
        rememberChallenge(challenge);
        String scope = challenge.scope();
        List<String> scopes = scope == null || scope.isBlank() ? List.of() : List.of(scope.trim().split("\\s+"));
        return new KindeAgentAuthorizationRequiredException("The resource requires additional scopes", scopes);
    }

    public synchronized KindeAgentToken refresh() throws IOException, InterruptedException {
        String issuer = tokenIssuer();
        KindeAgentToken token = store.getToken(issuer, options.getResourceUrl());
        if (token == null || token.refreshToken() == null || token.refreshToken().isBlank()) {
            throw new IllegalStateException("No refresh token is stored");
        }
        return refresh(issuer, token);
    }

    public void disconnect() throws IOException, InterruptedException {
        disconnect(false);
    }

    /**
     * Clears the active token and revokes it. Use {@link #retryPendingRevocations()} to retry failures
     * without disconnecting a later grant.
     * {@code forget} also clears the dynamic client registration.
     */
    public synchronized void disconnect(boolean forget) throws IOException, InterruptedException {
        requireNoRedirects();
        pendingAuthorizationGeneration++;
        pendingAuthorizations.clear();
        String issuer = tokenIssuer();
        String resourceUrl = options.getResourceUrl();
        if (forget) {
            store.withRegistrationLock(issuer, options.getRedirectUri(), () -> {
                KindeAgentRegistration registration = store.getRegistration(issuer, options.getRedirectUri());
                store.advanceRegistrationGeneration(issuer, options.getRedirectUri());
                disconnectToken(issuer, resourceUrl);
                if (registration != null) {
                    store.deleteRegistrationIfUnchanged(issuer, options.getRedirectUri(), registration);
                }
                return null;
            });
        } else {
            disconnectToken(issuer, resourceUrl);
        }
        retryPendingRevocations();
    }

    private void disconnectToken(String issuer, String resourceUrl) throws IOException, InterruptedException {
        store.withRefreshLock(issuer, resourceUrl, () -> {
            store.advanceDisconnectGeneration(issuer, resourceUrl);
            KindeAgentToken token = store.getToken(issuer, resourceUrl);
            if (token != null) {
                if (!store.deleteTokenIfUnchanged(issuer, resourceUrl, token)) {
                    throw new IOException("The stored token changed during disconnect; retry disconnect");
                }
                pendingRevocations.add(new PendingRevocation(issuer, token));
            }
            return token;
        });
    }

    /** Retries revocations retained by this instance without changing the current connection. */
    public synchronized void retryPendingRevocations() throws IOException, InterruptedException {
        requireNoRedirects();
        var revocations = pendingRevocations.iterator();
        IOException failure = null;
        while (revocations.hasNext()) {
            try {
                revoke(revocations.next());
                revocations.remove();
            } catch (IOException exception) {
                if (failure == null) {
                    failure = exception;
                } else {
                    failure.addSuppressed(exception);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    private void revoke(PendingRevocation pending) throws IOException, InterruptedException {
        validateConfiguredCredentialIssuer(pending.issuer(), pending.token().clientId());
        String endpoint = discoverAuthorizationServer(pending.issuer()).revocationEndpoint();
        if (endpoint == null) {
            throw new IOException("Authorization server metadata does not advertise a revocation endpoint");
        }
        KindeAgentToken token = pending.token();
        boolean hasRefreshToken = token.refreshToken() != null && !token.refreshToken().isBlank();
        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put("token", hasRefreshToken ? token.refreshToken() : token.accessToken());
        parameters.put("token_type_hint", hasRefreshToken ? "refresh_token" : "access_token");
        parameters.put("client_id", token.clientId());
        if ("client_secret_post".equals(token.tokenEndpointAuthMethod()) && token.clientSecret() != null) {
            parameters.put("client_secret", token.clientSecret());
        }
        HttpResponse<String> response = postForm(endpoint, parameters,
                "client_secret_basic".equals(token.tokenEndpointAuthMethod())
                        ? basicAuthorization(token.clientId(), token.clientSecret()) : null);
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("Token revocation returned HTTP " + response.statusCode());
        }
    }

    private record PendingRevocation(String issuer, KindeAgentToken token) {}

    public synchronized KindeAgentToken getStoredToken() throws IOException, InterruptedException {
        return store.getToken(tokenIssuer(), options.getResourceUrl());
    }

    /** Whether {@code uri} is the configured resource (or below it), i.e. may receive the agent's token. */
    public boolean coversResource(URI uri) {
        return uri != null && resourceCovers(options.getResourceUrl(), uri);
    }

    private KindeAgentToken refresh(String issuer, KindeAgentToken current) throws IOException, InterruptedException {
        return store.withRegistrationLock(issuer, options.getRedirectUri(), () ->
                store.withRefreshLock(issuer, options.getResourceUrl(), () -> {
                    KindeAgentToken stored = store.getToken(issuer, options.getResourceUrl());
                    if (!current.equals(stored)) {
                        return tokenAfterConcurrentRefresh(issuer);
                    }
                    return refreshStoredToken(issuer, current);
                }));
    }

    private KindeAgentToken refreshStoredToken(String issuer, KindeAgentToken current)
            throws IOException, InterruptedException {
        validateConfiguredCredentialIssuer(issuer, current.clientId());
        AuthorizationServer authorizationServer = discoverAuthorizationServer(issuer);
        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put("grant_type", "refresh_token");
        parameters.put("refresh_token", current.refreshToken());
        parameters.put("client_id", current.clientId());
        parameters.put("resource", options.getResourceUrl());
        if ("client_secret_post".equals(current.tokenEndpointAuthMethod())
                && current.clientSecret() != null) {
            parameters.put("client_secret", current.clientSecret());
        }
        HttpResponse<String> response = postForm(
                authorizationServer.tokenEndpoint(),
                parameters,
                "client_secret_basic".equals(current.tokenEndpointAuthMethod())
                        ? basicAuthorization(current.clientId(), current.clientSecret()) : null);
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            String errorCode = oauthErrorCode(response.body());
            if ("invalid_grant".equals(errorCode)) {
                String resourceUrl = options.getResourceUrl();
                if (!store.deleteTokenIfUnchanged(issuer, resourceUrl, current)) {
                    return tokenAfterConcurrentRefresh(issuer);
                }
                throw new KindeAgentAuthorizationRequiredException(
                        "The refresh token is no longer valid; begin authorization again");
            }
            if ("invalid_client".equals(errorCode)) {
                KindeAgentRegistration registration = store.getRegistration(issuer, options.getRedirectUri());
                if (registration != null && registration.clientId().equals(current.clientId())
                        && authorizationServer.registrationEndpoint() != null) {
                    if (!store.deleteTokenIfUnchanged(issuer, options.getResourceUrl(), current)) {
                        return tokenAfterConcurrentRefresh(issuer);
                    }
                    if (!store.deleteRegistrationIfUnchanged(issuer, options.getRedirectUri(), registration)) {
                        KindeAgentToken replacement = store.getToken(issuer, options.getResourceUrl());
                        if (replacement != null && replacement.expiresAt() > Instant.now().getEpochSecond()) {
                            return replacement;
                        }
                        throw new KindeAgentAuthorizationRequiredException(
                                "Dynamic client registration changed; begin authorization again");
                    }
                    KindeAgentRegistration renewed = register(authorizationServer);
                    store.saveRegistration(issuer, options.getRedirectUri(), renewed);
                    throw new KindeAgentAuthorizationRequiredException(
                            "Dynamic client registration was renewed; complete authorization again");
                }
                if (!store.deleteTokenIfUnchanged(issuer, options.getResourceUrl(), current)) {
                    return tokenAfterConcurrentRefresh(issuer);
                }
                throw new KindeAgentAuthorizationRequiredException(
                        "The stored client credentials are no longer valid; begin authorization again");
            }
        }
        JsonNode body = readSuccessfulResponse(response, "Token refresh");
        KindeAgentToken refreshed = tokenFromResponse(body, new ClientIdentity(
                current.clientId(), current.clientSecret(), current.tokenEndpointAuthMethod()));
        if (refreshed.refreshToken() == null || refreshed.scope() == null) {
            refreshed = new KindeAgentToken(
                    refreshed.accessToken(),
                    refreshed.refreshToken() == null ? current.refreshToken() : refreshed.refreshToken(),
                    refreshed.expiresAt(),
                    refreshed.scope() == null ? current.scope() : refreshed.scope(),
                    current.clientId(),
                    current.clientSecret(),
                    current.tokenEndpointAuthMethod());
        }
        if (store.replaceTokenIfUnchanged(issuer, options.getResourceUrl(), current, refreshed)) {
            return refreshed;
        }
        return tokenAfterConcurrentRefresh(issuer);
    }

    private KindeAgentToken tokenAfterConcurrentRefresh(String issuer) throws IOException {
        KindeAgentToken replacement = store.getToken(issuer, options.getResourceUrl());
        if (replacement == null) {
            throw new KindeAgentAuthorizationRequiredException(
                    "The stored token was removed during refresh; begin authorization again");
        }
        if (replacement.expiresAt() <= Instant.now().getEpochSecond()) {
            throw new IOException("The stored token changed during refresh; retry with the replacement");
        }
        return replacement;
    }

    private KindeProtectedResource discoverProtectedResource() throws IOException, InterruptedException {
        URI resource = URI.create(options.getResourceUrl());
        IOException probeFailure = null;
        if (resourceMetadataUrl == null) {
            try {
                var request = HttpRequest.newBuilder(resource).timeout(options.getRequestTimeout()).build();
                var probe = httpClient.send(request, info -> cancelBody());
                if (probe.statusCode() == 401) {
                    rememberChallenge(BearerChallenge.parse(wwwAuthenticate(probe)));
                }
            } catch (IOException exception) {
                // The resource may be unavailable while its well-known metadata is still reachable.
                probeFailure = exception;
            }
        }
        Set<String> candidates = new LinkedHashSet<>();
        if (resourceMetadataUrl != null) {
            candidates.add(resourceMetadataUrl);
        }
        candidates.add(resource.getScheme() + "://" + resource.getRawAuthority()
                + "/.well-known/oauth-protected-resource" + resource.getRawPath());
        candidates.add(resource.getScheme() + "://" + resource.getRawAuthority()
                + "/.well-known/oauth-protected-resource");
        for (String candidate : candidates) {
            HttpResponse<String> response;
            try {
                response = get(candidate);
            } catch (IOException exception) {
                if (probeFailure == null) {
                    probeFailure = exception;
                } else {
                    probeFailure.addSuppressed(exception);
                }
                continue;
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                continue;
            }
            JsonNode document;
            try {
                document = OBJECT_MAPPER.readTree(response.body());
                if (document == null) {
                    throw new IOException("Protected resource metadata is empty");
                }
            } catch (IOException exception) {
                if (!candidate.equals(resourceMetadataUrl)) {
                    throw exception;
                }
                if (probeFailure == null) {
                    probeFailure = exception;
                } else {
                    probeFailure.addSuppressed(exception);
                }
                continue;
            }
            String advertisedResource = document.path("resource").asText(null);
            JsonNode servers = document.path("authorization_servers");
            if (!options.getResourceUrl().equals(advertisedResource)
                    || !servers.isArray() || servers.isEmpty() || !servers.get(0).isTextual()) {
                throw new IOException("Protected resource metadata is missing valid resource or authorization_servers");
            }
            String issuer = servers.get(0).asText();
            URI issuerUri;
            try {
                issuerUri = URI.create(issuer);
            } catch (IllegalArgumentException exception) {
                throw new IOException("Protected resource metadata contains an invalid authorization server issuer", exception);
            }
            if (!"https".equalsIgnoreCase(issuerUri.getScheme()) || issuerUri.getHost() == null
                    || issuerUri.getRawUserInfo() != null || issuerUri.getRawQuery() != null
                    || issuerUri.getRawFragment() != null) {
                throw new IOException("Protected resource metadata contains an invalid authorization server issuer");
            }
            return new KindeProtectedResource(issuer);
        }
        throw new IOException("Could not retrieve protected resource metadata for " + options.getResourceUrl(),
                probeFailure);
    }

    private AuthorizationServer discoverAuthorizationServer(String issuer) throws IOException, InterruptedException {
        CachedAuthorizationServer cached = authorizationServers.get(issuer);
        if (cached != null && cached.fetchedAt().plus(METADATA_CACHE_TTL).isAfter(Instant.now())) {
            return cached.metadata();
        }
        AuthorizationServer metadata = fetchAuthorizationServer(issuer);
        authorizationServers.put(issuer, new CachedAuthorizationServer(metadata, Instant.now()));
        return metadata;
    }

    private AuthorizationServer fetchAuthorizationServer(String issuer) throws IOException, InterruptedException {
        URI issuerUri = URI.create(issuer);
        String host = issuerUri.getScheme() + "://" + issuerUri.getRawAuthority();
        String path = issuerUri.getRawPath() == null ? "" : issuerUri.getRawPath();
        List<String> candidates = new ArrayList<>();
        candidates.add(host + "/.well-known/oauth-authorization-server" + path);
        if (!path.isEmpty()) {
            candidates.add(host + "/.well-known/openid-configuration" + path);
            candidates.add(issuer + "/.well-known/openid-configuration");
        } else {
            candidates.add(host + "/.well-known/openid-configuration");
        }
        IOException parseFailure = null;
        for (String candidate : candidates) {
            HttpResponse<String> response = get(candidate);
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                continue;
            }
            JsonNode document;
            try {
                document = OBJECT_MAPPER.readTree(response.body());
                if (document == null) {
                    throw new IOException("Authorization server metadata is empty");
                }
            } catch (IOException exception) {
                if (parseFailure == null) {
                    parseFailure = exception;
                } else {
                    parseFailure.addSuppressed(exception);
                }
                continue;
            }
            if (!issuer.equals(document.path("issuer").asText())) {
                throw new IOException("Authorization server metadata issuer does not match the discovered issuer");
            }
            if (!contains(document.path("code_challenge_methods_supported"), "S256")) {
                throw new IOException("Authorization server metadata does not support PKCE S256");
            }
            return new AuthorizationServer(
                    issuer,
                    endpoint(document, "authorization_endpoint", true),
                    endpoint(document, "token_endpoint", true),
                    endpoint(document, "registration_endpoint", false),
                    endpoint(document, "revocation_endpoint", false),
                    document.path("client_id_metadata_document_supported").asBoolean(false),
                    document.path("authorization_response_iss_parameter_supported").asBoolean(false));
        }
        throw new IOException("Could not retrieve authorization server metadata for " + issuer, parseFailure);
    }

    private ClientIdentity chooseClient(AuthorizationServer authorizationServer, long generation)
            throws IOException, InterruptedException {
        if (options.getClientMetadataUrl() != null
                && authorizationServer.clientIdMetadataDocumentSupported()) {
            return new ClientIdentity(options.getClientMetadataUrl(), null, "none");
        }
        if (options.getClientId() != null) {
            validateConfiguredCredentialIssuer(authorizationServer.issuer(), options.getClientId());
            return new ClientIdentity(
                    options.getClientId(),
                    options.getClientSecret(),
                    options.getClientSecret() == null ? "none" : "client_secret_basic");
        }

        String registrationEndpoint = authorizationServer.registrationEndpoint();
        if (registrationEndpoint == null) {
            throw new IOException("Authorization server supports neither CIMD nor dynamic registration; configure clientId");
        }
        String issuer = authorizationServer.issuer();
        String redirectUri = options.getRedirectUri();
        RegistrationSnapshot snapshot = store.withRegistrationLock(issuer, redirectUri, () ->
                new RegistrationSnapshot(store.getRegistration(issuer, redirectUri),
                        store.getRegistrationGeneration(issuer, redirectUri)));
        KindeAgentRegistration registration = snapshot.registration();
        if (registration == null || registration.expiresSoon()) {
            registration = register(authorizationServer);
            KindeAgentRegistration created = registration;
            synchronized (this) {
                if (generation != pendingAuthorizationGeneration) {
                    throw new IllegalStateException("Pending authorization was invalidated by disconnect");
                }
                registration = store.withRegistrationLock(issuer, redirectUri, () -> {
                    if (snapshot.generation() != store.getRegistrationGeneration(issuer, redirectUri)) {
                        throw new IllegalStateException("Pending authorization was invalidated by disconnect");
                    }
                    KindeAgentRegistration current = store.getRegistration(issuer, redirectUri);
                    if (!Objects.equals(current, snapshot.registration())) {
                        if (current == null || current.expiresSoon()) {
                            throw new IllegalStateException("Dynamic client registration changed; begin authorization again");
                        }
                        return current;
                    }
                    store.saveRegistration(issuer, redirectUri, created);
                    return created;
                });
            }
        }
        return new ClientIdentity(
                registration.clientId(), registration.clientSecret(), registration.tokenEndpointAuthMethod());
    }

    private void validateConfiguredCredentialIssuer(String issuer, String clientId) throws IOException {
        if (options.getClientSecret() != null && options.getClientId().equals(clientId)
                && !options.getTrustedIssuer().equals(issuer)) {
            throw new IOException("Discovered authorization server does not match trustedIssuer");
        }
    }

    private KindeAgentRegistration register(AuthorizationServer authorizationServer)
            throws IOException, InterruptedException {
        KindeAgentRegistration previous = store.getRegistration(authorizationServer.issuer(), options.getRedirectUri());
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("redirect_uris", List.of(options.getRedirectUri()));
        metadata.put("client_name", options.getClientName());
        metadata.put("grant_types", List.of("authorization_code", "refresh_token"));
        metadata.put("response_types", List.of("code"));
        metadata.put("token_endpoint_auth_method", "none");
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(authorizationServer.registrationEndpoint()))
                .timeout(options.getRequestTimeout())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(OBJECT_MAPPER.writeValueAsString(metadata)))
                .build();
        HttpResponse<String> response = sendWithDeadline(request);
        if (response.statusCode() == 404) {
            if (previous != null && previous.expiresSoon()) {
                store.deleteRegistrationIfUnchanged(authorizationServer.issuer(), options.getRedirectUri(), previous);
            }
            authorizationServers.remove(authorizationServer.issuer());
            throw new IOException("Dynamic client registration endpoint was not found; the application may have been deleted");
        }
        if (response.statusCode() == 429) {
            throw new IOException("Dynamic client registration is rate limited; try again later");
        }
        JsonNode body = readSuccessfulResponse(response, "Dynamic client registration");
        String clientId = body.path("client_id").asText(null);
        if (clientId == null || clientId.isBlank()) {
            throw new IOException("Dynamic client registration response did not contain client_id");
        }
        return new KindeAgentRegistration(
                clientId,
                body.path("client_secret").asText(null),
                body.path("token_endpoint_auth_method").asText(
                        body.hasNonNull("client_secret") ? "client_secret_basic" : "none"),
                body.path("client_secret_expires_at").asLong(0));
    }

    private HttpResponse<String> postForm(String endpoint, Map<String, String> parameters, String authorization)
            throws IOException, InterruptedException {
        requireNoRedirects();
        HttpRequest.Builder request = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .timeout(options.getRequestTimeout())
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(encode(parameters)));
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        return sendWithDeadline(request.build());
    }

    private void requireNoRedirects() {
        if (httpClient.followRedirects() != HttpClient.Redirect.NEVER) {
            throw new IllegalStateException("Authenticated requests require an HttpClient with redirects disabled");
        }
    }

    private boolean forgetRegistration(String issuer, String redirectUri, String clientId) {
        KindeAgentRegistration registration = store.getRegistration(issuer, redirectUri);
        if (registration == null || !registration.clientId().equals(clientId)) {
            return false;
        }
        return store.deleteRegistrationIfUnchanged(issuer, redirectUri, registration);
    }

    private void rememberChallenge(BearerChallenge challenge) {
        if (challenge == null || challenge.resourceMetadata() == null) {
            return;
        }
        try {
            URI metadata = URI.create(challenge.resourceMetadata());
            URI resource = URI.create(options.getResourceUrl());
            boolean sameOrigin = resource.getScheme().equalsIgnoreCase(metadata.getScheme())
                    && resource.getRawAuthority().equalsIgnoreCase(metadata.getRawAuthority());
            if ((sameOrigin || "https".equalsIgnoreCase(metadata.getScheme())) && metadata.getHost() != null
                    && metadata.getRawUserInfo() == null && metadata.getRawFragment() == null) {
                resourceMetadataUrl = metadata.toString();
            }
        } catch (IllegalArgumentException ignored) {
            // A malformed hint falls back to the well-known locations.
        }
    }

    private static List<String> wwwAuthenticate(HttpResponse<?> response) {
        return response.headers() == null ? List.of() : response.headers().allValues("WWW-Authenticate");
    }

    private static HttpRequest withBearer(HttpRequest request, String accessToken) {
        return HttpRequest.newBuilder(request, (name, value) -> !name.equalsIgnoreCase("Authorization"))
                .header("Authorization", "Bearer " + accessToken)
                .build();
    }

    private HttpResponse<String> get(String url) throws IOException, InterruptedException {
        return sendWithDeadline(
                HttpRequest.newBuilder().uri(URI.create(url)).timeout(options.getRequestTimeout()).GET().build());
    }

    private HttpResponse<String> sendWithDeadline(HttpRequest request) throws IOException, InterruptedException {
        CompletableFuture<HttpResponse<String>> exchange =
                httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        try {
            return exchange.get(options.getRequestTimeout().toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException exception) {
            exchange.cancel(true);
            throw new HttpTimeoutException("Kinde agent authorization server response timed out");
        } catch (InterruptedException exception) {
            exchange.cancel(true);
            throw exception;
        } catch (CancellationException exception) {
            throw new IOException("Kinde agent authorization server response was cancelled", exception);
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause();
            while (cause instanceof CompletionException && cause.getCause() != null) {
                cause = cause.getCause();
            }
            if (cause instanceof IOException ioException) {
                throw ioException;
            }
            if (cause instanceof InterruptedException interruptedException) {
                Thread.currentThread().interrupt();
                throw interruptedException;
            }
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new IOException("Kinde agent authorization server request failed", cause);
        }
    }

    private static JsonNode readSuccessfulResponse(HttpResponse<String> response, String operation)
            throws IOException {
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            String error = "unknown error";
            try {
                JsonNode body = OBJECT_MAPPER.readTree(response.body());
                error = body.path("error").asText(error);
                String description = body.path("error_description").asText(null);
                if (description != null && !description.isBlank()) {
                    error += ": " + description;
                }
            } catch (IOException ignored) {
                // Preserve the HTTP status when the server does not return a JSON OAuth error.
            }
            throw new IOException(operation + " failed with HTTP " + response.statusCode() + " (" + error + ")");
        }
        return OBJECT_MAPPER.readTree(response.body());
    }

    private static String oauthErrorCode(String body) {
        try {
            return OBJECT_MAPPER.readTree(body).path("error").asText(null);
        } catch (IOException exception) {
            return null;
        }
    }

    private static KindeAgentToken tokenFromResponse(JsonNode body, ClientIdentity client) throws IOException {
        String accessToken = body.path("access_token").asText(null);
        if (accessToken == null || accessToken.isBlank()) {
            throw new IOException("Token response did not contain access_token");
        }
        long expiresIn = body.path("expires_in").asLong(0);
        long expiresAt;
        if (expiresIn > 0) {
            expiresAt = Instant.now().getEpochSecond() + expiresIn;
        } else {
            try {
                var expiration = com.nimbusds.jwt.SignedJWT.parse(accessToken)
                        .getJWTClaimsSet()
                        .getExpirationTime();
                if (expiration == null || !expiration.toInstant().isAfter(Instant.now())) {
                    throw new IOException("Token response is missing a usable expires_in or JWT exp claim");
                }
                expiresAt = expiration.toInstant().getEpochSecond();
            } catch (java.text.ParseException exception) {
                throw new IOException("Token response is missing expires_in and access_token has no usable exp claim",
                        exception);
            }
        }
        return new KindeAgentToken(
                accessToken,
                body.path("refresh_token").asText(null),
                expiresAt,
                body.path("scope").asText(null),
                client.clientId(),
                client.clientSecret(),
                client.authMethod());
    }

    private String tokenIssuer() throws IOException, InterruptedException {
        if (issuer == null) {
            issuer = discoverProtectedResource().issuer();
        }
        return issuer;
    }

    private static boolean resourceCovers(String advertised, URI resource) {
        URI metadataResource = URI.create(advertised);
        if (resource.isOpaque() || !metadataResource.getScheme().equalsIgnoreCase(resource.getScheme())
                || !metadataResource.getRawAuthority().equalsIgnoreCase(resource.getRawAuthority())) {
            return false;
        }
        if (!isUnambiguousPath(metadataResource) || !isUnambiguousPath(resource)) {
            return false;
        }
        String basePath = normalizePath(metadataResource.getRawPath());
        String resourcePath = normalizePath(resource.getRawPath());
        return resourcePath.equals(basePath) || resourcePath.startsWith(basePath.endsWith("/")
                ? basePath : basePath + "/");
    }

    private static boolean isUnambiguousPath(URI uri) {
        String decoded = uri.getPath();
        String raw = uri.getRawPath().toLowerCase(java.util.Locale.ROOT);
        if (decoded.indexOf('%') >= 0 || decoded.indexOf('\\') >= 0 || decoded.indexOf(';') >= 0
                || decoded.contains("//")
                || raw.contains("%2f")) {
            return false;
        }
        for (String segment : decoded.split("/")) {
            if (segment.equals(".") || segment.equals("..")) {
                return false;
            }
        }
        return true;
    }

    private static String normalizePath(String value) {
        if (value == null || value.isEmpty() || value.equals("/")) {
            return "/";
        }
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    private static String endpoint(JsonNode document, String name, boolean required) throws IOException {
        String value = document.path(name).asText(null);
        if (value == null || value.isBlank()) {
            if (required) {
                throw new IOException("Authorization server metadata is missing " + name);
            }
            return null;
        }
        URI uri = URI.create(value);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getRawUserInfo() != null || uri.getRawFragment() != null) {
            throw new IOException("Authorization server metadata contains an invalid " + name);
        }
        return value;
    }

    private static boolean contains(JsonNode values, String expected) {
        if (values.isArray()) {
            for (JsonNode value : values) {
                if (expected.equals(value.asText())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String encode(Map<String, String> parameters) {
        StringJoiner joiner = new StringJoiner("&");
        parameters.forEach((key, value) -> joiner.add(formValue(key) + "=" + formValue(value)));
        return joiner.toString();
    }

    private static String formValue(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    private static byte[] sha256(byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value);
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required by the Java runtime", exception);
        }
    }

    private static String basicAuthorization(ClientIdentity client) {
        if (!"client_secret_basic".equals(client.authMethod()) || client.clientSecret() == null) {
            return null;
        }
        return basicAuthorization(client.clientId(), client.clientSecret());
    }

    private static String basicAuthorization(String clientId, String clientSecret) {
        String credentials = formValue(clientId) + ":" + formValue(clientSecret);
        return "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
    }

    private record KindeProtectedResource(String issuer) {
    }

    private record AuthorizationServer(
            String issuer,
            String authorizationEndpoint,
            String tokenEndpoint,
            String registrationEndpoint,
            String revocationEndpoint,
            boolean clientIdMetadataDocumentSupported,
            boolean authorizationResponseIssuerSupported) {
    }

    private record CachedAuthorizationServer(AuthorizationServer metadata, Instant fetchedAt) {
    }

    private record ClientIdentity(String clientId, String clientSecret, String authMethod) {
    }

    private record RegistrationSnapshot(KindeAgentRegistration registration, long generation) {
    }

    private record PendingAuthorization(
            String state,
            String codeVerifier,
            ClientIdentity client,
            AuthorizationServer authorizationServer,
            String redirectUri,
            Instant createdAt,
            long disconnectGeneration) {
    }
}
