package com.kinde.agents.client;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

public final class KindeAgentClientOptions {
    private final String resourceUrl;
    private final String clientMetadataUrl;
    private final String clientId;
    private final String clientSecret;
    private final String trustedIssuer;
    private final String clientName;
    private final String redirectUri;
    private final List<String> scopes;
    private final Duration requestTimeout;

    private KindeAgentClientOptions(Builder builder) {
        this.resourceUrl = requireHttps(builder.resourceUrl, "resourceUrl");
        this.clientMetadataUrl = builder.clientMetadataUrl;
        if (clientMetadataUrl != null) {
            KindeClientMetadataDocument.validateClientId(clientMetadataUrl);
        }
        this.clientId = builder.clientId;
        this.clientSecret = builder.clientSecret;
        this.trustedIssuer = builder.trustedIssuer == null
                ? null : requireHttps(builder.trustedIssuer, "trustedIssuer");
        this.clientName = builder.clientName == null || builder.clientName.isBlank()
                ? "Kinde Agent" : builder.clientName.trim();
        this.redirectUri = validateRedirectUri(builder.redirectUri, this.clientMetadataUrl);
        this.requestTimeout = Objects.requireNonNull(builder.requestTimeout, "requestTimeout");
        if (requestTimeout.isZero() || requestTimeout.isNegative()) {
            throw new IllegalArgumentException("requestTimeout must be positive");
        }
        var scopes = new LinkedHashSet<String>();
        addScopes(scopes, builder.scopes);
        this.scopes = List.copyOf(scopes);
        if (clientId != null && clientId.isBlank()) {
            throw new IllegalArgumentException("clientId cannot be blank");
        }
        if (clientSecret != null && clientSecret.isBlank()) {
            throw new IllegalArgumentException("clientSecret cannot be blank");
        }
        if (clientSecret != null && clientId == null) {
            throw new IllegalArgumentException("clientSecret requires clientId");
        }
        if (clientSecret != null && trustedIssuer == null) {
            throw new IllegalArgumentException("clientSecret requires trustedIssuer");
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    public String getResourceUrl() {
        return resourceUrl;
    }

    public String getClientMetadataUrl() {
        return clientMetadataUrl;
    }

    public String getClientId() {
        return clientId;
    }

    public String getClientSecret() {
        return clientSecret;
    }

    public String getTrustedIssuer() {
        return trustedIssuer;
    }

    public String getClientName() {
        return clientName;
    }

    public String getRedirectUri() {
        return redirectUri;
    }

    public List<String> getScopes() {
        return scopes.isEmpty() ? List.of("offline") : scopes;
    }

    static void addScopes(Collection<String> destination, Collection<String> entries) {
        for (String entry : entries) {
            if (entry == null || entry.isBlank()) {
                continue;
            }
            for (String scope : entry.strip().split("\\s+")) {
                if (!scope.equalsIgnoreCase("openid")) {
                    destination.add(scope);
                }
            }
        }
    }

    public Duration getRequestTimeout() {
        return requestTimeout;
    }

    private static String requireHttps(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        URI uri = URI.create(value);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException(name
                    + " must be an https URL without user info, query, or fragment");
        }
        return value;
    }

    private static String validateRedirectUri(String value, String clientMetadataUrl) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("redirectUri is required");
        }
        URI redirect = URI.create(value);
        if (redirect.getRawUserInfo() != null || redirect.getRawFragment() != null || redirect.getHost() == null) {
            throw new IllegalArgumentException("redirectUri must not contain user info or a fragment");
        }
        boolean https = "https".equalsIgnoreCase(redirect.getScheme());
        boolean loopback = "http".equalsIgnoreCase(redirect.getScheme())
                && ("localhost".equalsIgnoreCase(redirect.getHost())
                || "127.0.0.1".equals(redirect.getHost())
                || "[::1]".equals(redirect.getHost())
                || "::1".equals(redirect.getHost()));
        if (!https && !loopback) {
            throw new IllegalArgumentException("redirectUri must use https or an http loopback host");
        }
        if (https && clientMetadataUrl != null
                && !URI.create(clientMetadataUrl).getHost().equalsIgnoreCase(redirect.getHost())) {
            throw new IllegalArgumentException("An https redirectUri must use the CIMD document host");
        }
        return value;
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value;
    }

    public static final class Builder {
        private String resourceUrl;
        private String clientMetadataUrl;
        private String clientId;
        private String clientSecret;
        private String trustedIssuer;
        private String clientName;
        private String redirectUri;
        private final List<String> scopes = new ArrayList<>();
        private Duration requestTimeout = Duration.ofSeconds(10);

        private Builder() {
        }

        public Builder resourceUrl(String resourceUrl) {
            this.resourceUrl = resourceUrl;
            return this;
        }

        public Builder clientMetadataUrl(String clientMetadataUrl) {
            this.clientMetadataUrl = clientMetadataUrl;
            return this;
        }

        public Builder clientId(String clientId) {
            this.clientId = clientId;
            return this;
        }

        public Builder clientSecret(String clientSecret) {
            this.clientSecret = clientSecret;
            return this;
        }

        public Builder trustedIssuer(String trustedIssuer) {
            this.trustedIssuer = trustedIssuer;
            return this;
        }

        public Builder clientName(String clientName) {
            this.clientName = clientName;
            return this;
        }

        public Builder redirectUri(String redirectUri) {
            this.redirectUri = redirectUri;
            return this;
        }

        public Builder scopes(List<String> scopes) {
            this.scopes.clear();
            if (scopes != null) {
                this.scopes.addAll(scopes);
            }
            return this;
        }

        public Builder requestTimeout(Duration requestTimeout) {
            this.requestTimeout = requestTimeout;
            return this;
        }

        public KindeAgentClientOptions build() {
            return new KindeAgentClientOptions(this);
        }
    }
}
