package com.kinde.agents;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jwt.SignedJWT;
import java.io.IOException;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class KindeIntrospectionTokenVerifier implements KindeTokenVerifier {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final Logger LOGGER = LoggerFactory.getLogger(KindeIntrospectionTokenVerifier.class);
    private final KindeAgentAuthOptions options;
    private final HttpClient httpClient;

    public KindeIntrospectionTokenVerifier(KindeAgentAuthOptions options, HttpClient httpClient) {
        this.options = Objects.requireNonNull(options, "options");
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        if (options.getApplicationClientSecret() == null) {
            throw new IllegalArgumentException("applicationClientSecret is required for token introspection");
        }
    }

    @Override
    public KindeAgentAuthContext verify(String token) throws KindeAgentAuthException {
        JsonNode response = introspect(token);
        if (!response.path("active").asBoolean(false)) {
            throw invalidToken();
        }
        if (!containsAudience(response.path("aud"), options.getResourceUrl())) {
            throw invalidToken();
        }

        Map<String, Object> claims;
        try {
            // Kinde introspection is the trust boundary: it validates the signed token before
            // returning active=true. These claims are decoded without local signature verification.
            claims = new LinkedHashMap<>(SignedJWT.parse(token).getJWTClaimsSet().getClaims());
        } catch (Exception exception) {
            throw invalidToken();
        }

        long expiresAt = response.path("exp").asLong(numberClaim(claims.get("exp")));
        if (expiresAt > 0 && expiresAt < Instant.now().minus(options.getClockTolerance()).getEpochSecond()) {
            throw invalidToken();
        }

        return new KindeAgentAuthContext(
                token,
                firstText(response, claims, "sub"),
                text(claims.get("email")),
                text(claims.get("org_code")),
                strings(claims.get("permissions")),
                roleNames(claims.get("roles")),
                scopes(firstText(response, claims, "scope"), claims.get("scp")),
                firstText(response, claims, "client_id", "azp"),
                expiresAt,
                claims);
    }

    private JsonNode introspect(String token) throws KindeAgentAuthException {
        if (httpClient.followRedirects() != HttpClient.Redirect.NEVER) {
            throw new IllegalStateException("HttpClient automatic redirects must be disabled for token introspection");
        }
        String credentials = URLEncoder.encode(options.getApplicationClientId(), StandardCharsets.UTF_8)
                + ":" + URLEncoder.encode(options.getApplicationClientSecret(), StandardCharsets.UTF_8);
        String basic = Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
        String form = "token=" + URLEncoder.encode(token, StandardCharsets.UTF_8);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(java.net.URI.create(options.getIntrospectionUrl()))
                .timeout(options.getRequestTimeout())
                .header("Authorization", "Basic " + basic)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .build();
        try {
            HttpResponse<String> response = sendWithDeadline(request);
            if (response.statusCode() != 200) {
                // Kinde answers 401 both for an inactive token and for bad application credentials;
                // only the error code distinguishes a rejected token from a misconfigured server.
                if ("token_inactive".equals(errorCode(response.body()))) {
                    throw invalidToken();
                }
                LOGGER.error("Kinde token introspection returned HTTP {}", response.statusCode());
                throw new KindeAgentAuthException(
                        KindeAgentAuthException.Failure.AUTHORIZATION_SERVER_UNAVAILABLE,
                        "Kinde token introspection returned HTTP " + response.statusCode());
            }
            return OBJECT_MAPPER.readTree(response.body());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw unavailable(exception);
        } catch (IOException exception) {
            throw unavailable(exception);
        }
    }

    private HttpResponse<String> sendWithDeadline(HttpRequest request) throws IOException, InterruptedException {
        CompletableFuture<HttpResponse<String>> exchange =
                httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        try {
            return exchange.get(options.getRequestTimeout().toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException exception) {
            exchange.cancel(true);
            throw new HttpTimeoutException("Kinde token introspection response timed out");
        } catch (InterruptedException exception) {
            exchange.cancel(true);
            throw exception;
        } catch (CancellationException exception) {
            throw new IOException("Kinde token introspection response was cancelled", exception);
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
            throw new IOException("Kinde token introspection request failed", cause);
        }
    }

    private static String errorCode(String body) {
        try {
            return OBJECT_MAPPER.readTree(body).path("error").asText(null);
        } catch (IOException exception) {
            return null;
        }
    }

    private KindeAgentAuthException invalidToken() {
        return new KindeAgentAuthException(
                KindeAgentAuthException.Failure.INVALID_TOKEN, "The access token is invalid");
    }

    private KindeAgentAuthException unavailable(Exception cause) {
        return new KindeAgentAuthException(
                KindeAgentAuthException.Failure.AUTHORIZATION_SERVER_UNAVAILABLE,
                "Kinde token introspection is unavailable", cause);
    }

    private static boolean containsAudience(JsonNode audience, String expected) {
        if (audience.isArray()) {
            for (JsonNode value : audience) {
                if (expected.equals(value.asText())) {
                    return true;
                }
            }
        } else if (audience.isTextual()) {
            return expected.equals(audience.asText());
        }
        return false;
    }

    private static String firstText(JsonNode response, Map<String, Object> claims, String... names) {
        for (String name : names) {
            JsonNode value = response.get(name);
            if (value != null && value.isValueNode() && !value.isNull() && !value.asText().isBlank()) {
                return value.asText();
            }
            String claim = text(claims.get(name));
            if (claim != null && !claim.isBlank()) {
                return claim;
            }
        }
        return null;
    }

    private static List<String> strings(Object value) {
        if (value instanceof List<?> list) {
            List<String> result = new ArrayList<>();
            for (Object item : list) {
                if (item != null) {
                    result.add(item.toString());
                }
            }
            return result;
        }
        if (value instanceof String string && !string.isBlank()) {
            return List.of(string.split("\\s+"));
        }
        return Collections.emptyList();
    }

    private static List<String> roleNames(Object value) {
        List<String> roles = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object role : list) {
                if (role instanceof Map<?, ?> map && map.get("key") != null) {
                    roles.add(map.get("key").toString());
                } else if (role != null) {
                    roles.add(role.toString());
                }
            }
        }
        return roles;
    }

    private static List<String> scopes(String scope, Object scp) {
        if (scope != null && !scope.isBlank()) {
            return List.of(scope.trim().split("\\s+"));
        }
        return strings(scp);
    }

    private static String text(Object value) {
        return value == null ? null : value.toString();
    }

    private static long numberClaim(Object value) {
        if (value instanceof java.util.Date date) {
            return date.toInstant().getEpochSecond();
        }
        return value instanceof Number number ? number.longValue() : 0L;
    }
}
