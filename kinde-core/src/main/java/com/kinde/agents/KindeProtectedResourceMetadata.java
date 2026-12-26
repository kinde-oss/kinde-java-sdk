package com.kinde.agents;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public final class KindeProtectedResourceMetadata {
    @JsonProperty("resource")
    private final String resource;
    @JsonProperty("authorization_servers")
    private final List<String> authorizationServers;
    @JsonProperty("bearer_methods_supported")
    private final List<String> bearerMethodsSupported = List.of("header");
    @JsonProperty("scopes_supported")
    private final List<String> scopesSupported;
    @JsonProperty("resource_name")
    private final String resourceName;

    public KindeProtectedResourceMetadata(KindeAgentAuthOptions options) {
        this.resource = options.getResourceUrl();
        this.authorizationServers = List.of(options.getIssuer());
        this.scopesSupported = options.getScopesSupported();
        this.resourceName = options.getResourceName();
    }

    public String getResource() {
        return resource;
    }

    public List<String> getAuthorizationServers() {
        return authorizationServers;
    }

    public List<String> getBearerMethodsSupported() {
        return bearerMethodsSupported;
    }

    public List<String> getScopesSupported() {
        return scopesSupported;
    }

    public String getResourceName() {
        return resourceName;
    }
}
