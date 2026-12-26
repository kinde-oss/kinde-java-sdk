package com.kinde.agents;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

public final class KindeAgentAuthOptions {
    private final String domain;
    private final String applicationClientId;
    private final String applicationClientSecret;
    private final String resourceUrl;
    private final List<String> scopesSupported;
    private final String resourceName;
    private final Duration requestTimeout;
    private final Duration clockTolerance;

    private KindeAgentAuthOptions(Builder builder) {
        this.domain = normalizeDomain(builder.domain);
        this.applicationClientId = requireText(builder.applicationClientId, "applicationClientId");
        this.applicationClientSecret = builder.applicationClientSecret == null
                || builder.applicationClientSecret.isBlank() ? null : builder.applicationClientSecret.trim();
        this.resourceUrl = validateResourceUrl(builder.resourceUrl);
        LinkedHashSet<String> scopes = new LinkedHashSet<>(builder.scopesSupported);
        scopes.add("offline");
        this.scopesSupported = List.copyOf(scopes);
        this.resourceName = builder.resourceName;
        this.requestTimeout = Objects.requireNonNull(builder.requestTimeout, "requestTimeout");
        this.clockTolerance = Objects.requireNonNull(builder.clockTolerance, "clockTolerance");
        if (requestTimeout.isZero() || requestTimeout.isNegative()) {
            throw new IllegalArgumentException("requestTimeout must be positive");
        }
        if (clockTolerance.isNegative()) {
            throw new IllegalArgumentException("clockTolerance cannot be negative");
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    public String getDomain() {
        return domain;
    }

    public String getApplicationClientId() {
        return applicationClientId;
    }

    public String getApplicationClientSecret() {
        return applicationClientSecret;
    }

    public String getResourceUrl() {
        return resourceUrl;
    }

    public List<String> getScopesSupported() {
        return scopesSupported;
    }

    public String getResourceName() {
        return resourceName;
    }

    public Duration getRequestTimeout() {
        return requestTimeout;
    }

    public Duration getClockTolerance() {
        return clockTolerance;
    }

    public String getIssuer() {
        return domain + "/oauth2/agents/" + applicationClientId;
    }

    public String getAuthorizationServerMetadataUrl() {
        return domain + "/.well-known/oauth-authorization-server/oauth2/agents/" + applicationClientId;
    }

    public String getJwksUrl() {
        return domain + "/.well-known/jwks";
    }

    public String getIntrospectionUrl() {
        return getIssuer() + "/introspect";
    }

    public String getRevocationUrl() {
        return getIssuer() + "/revoke";
    }

    public String getProtectedResourceMetadataPath() {
        String path = URI.create(resourceUrl).getRawPath();
        return "/.well-known/oauth-protected-resource" + (path == null || path.equals("/") ? "" : path);
    }

    public String getProtectedResourceMetadataUrl() {
        URI resource = URI.create(resourceUrl);
        return resource.getScheme() + "://" + resource.getRawAuthority() + getProtectedResourceMetadataPath();
    }

    private static String normalizeDomain(String value) {
        String domain = requireText(value, "domain");
        while (domain.endsWith("/")) {
            domain = domain.substring(0, domain.length() - 1);
        }
        URI uri = URI.create(domain);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null || uri.getRawPath() != null && !uri.getRawPath().isEmpty()) {
            throw new IllegalArgumentException("domain must be an https origin without a path, query, or fragment");
        }
        return domain;
    }

    private static String validateResourceUrl(String value) {
        String resourceUrl = requireText(value, "resourceUrl");
        try {
            URI uri = new URI(resourceUrl);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
                throw new IllegalArgumentException("resourceUrl must be an https URL without user info, query, or fragment");
            }
        } catch (URISyntaxException exception) {
            throw new IllegalArgumentException("resourceUrl must be a valid absolute URL", exception);
        }
        return resourceUrl;
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value.trim();
    }

    public static final class Builder {
        private String domain;
        private String applicationClientId;
        private String applicationClientSecret;
        private String resourceUrl;
        private final List<String> scopesSupported = new ArrayList<>();
        private String resourceName;
        private Duration requestTimeout = Duration.ofSeconds(5);
        private Duration clockTolerance = Duration.ofSeconds(30);

        private Builder() {
        }

        public Builder domain(String domain) {
            this.domain = domain;
            return this;
        }

        public Builder applicationClientId(String applicationClientId) {
            this.applicationClientId = applicationClientId;
            return this;
        }

        public Builder applicationClientSecret(String applicationClientSecret) {
            this.applicationClientSecret = applicationClientSecret;
            return this;
        }

        public Builder resourceUrl(String resourceUrl) {
            this.resourceUrl = resourceUrl;
            return this;
        }

        public Builder scopesSupported(List<String> scopesSupported) {
            this.scopesSupported.clear();
            if (scopesSupported != null) {
                this.scopesSupported.addAll(scopesSupported);
            }
            return this;
        }

        public Builder resourceName(String resourceName) {
            this.resourceName = resourceName;
            return this;
        }

        public Builder requestTimeout(Duration requestTimeout) {
            this.requestTimeout = requestTimeout;
            return this;
        }

        public Builder clockTolerance(Duration clockTolerance) {
            this.clockTolerance = clockTolerance;
            return this;
        }

        public KindeAgentAuthOptions build() {
            return new KindeAgentAuthOptions(this);
        }
    }
}
