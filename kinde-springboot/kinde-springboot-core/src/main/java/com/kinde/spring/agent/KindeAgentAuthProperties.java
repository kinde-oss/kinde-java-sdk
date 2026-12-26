package com.kinde.spring.agent;

import com.kinde.agents.KindeAgentAuthOptions;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("kinde.agent-auth")
public class KindeAgentAuthProperties {
    private String domain;
    private String applicationClientId;
    private String applicationClientSecret;
    private String resourceUrl;
    private String verification = "introspection";
    private List<String> scopesSupported = new ArrayList<>(List.of("offline"));
    private String resourceName;
    private boolean authorizationServerMetadataEnabled;
    private String clientMetadataUrl;
    private String clientMetadataPath = "/oauth/client-metadata.json";
    private String clientMetadataName;
    private String clientUri;
    private String logoUri;
    private List<String> redirectUris = new ArrayList<>();

    public KindeAgentAuthOptions toOptions() {
        return KindeAgentAuthOptions.builder()
                .domain(domain)
                .applicationClientId(applicationClientId)
                .applicationClientSecret(applicationClientSecret)
                .resourceUrl(resourceUrl)
                .scopesSupported(scopesSupported)
                .resourceName(resourceName)
                .build();
    }

    public String getDomain() {
        return domain;
    }

    public void setDomain(String domain) {
        this.domain = domain;
    }

    public String getApplicationClientId() {
        return applicationClientId;
    }

    public void setApplicationClientId(String applicationClientId) {
        this.applicationClientId = applicationClientId;
    }

    public String getApplicationClientSecret() {
        return applicationClientSecret;
    }

    public void setApplicationClientSecret(String applicationClientSecret) {
        this.applicationClientSecret = applicationClientSecret;
    }

    public String getResourceUrl() {
        return resourceUrl;
    }

    public void setResourceUrl(String resourceUrl) {
        this.resourceUrl = resourceUrl;
    }

    public String getVerification() {
        return verification;
    }

    public void setVerification(String verification) {
        this.verification = verification;
    }

    public List<String> getScopesSupported() {
        return scopesSupported;
    }

    public void setScopesSupported(List<String> scopesSupported) {
        this.scopesSupported = scopesSupported == null ? new ArrayList<>() : new ArrayList<>(scopesSupported);
    }

    public String getResourceName() {
        return resourceName;
    }

    public void setResourceName(String resourceName) {
        this.resourceName = resourceName;
    }

    public boolean isAuthorizationServerMetadataEnabled() {
        return authorizationServerMetadataEnabled;
    }

    public void setAuthorizationServerMetadataEnabled(boolean authorizationServerMetadataEnabled) {
        this.authorizationServerMetadataEnabled = authorizationServerMetadataEnabled;
    }

    public String getClientMetadataUrl() {
        return clientMetadataUrl;
    }

    public void setClientMetadataUrl(String clientMetadataUrl) {
        this.clientMetadataUrl = clientMetadataUrl;
    }

    public String getClientMetadataPath() {
        return clientMetadataPath;
    }

    public void setClientMetadataPath(String clientMetadataPath) {
        this.clientMetadataPath = clientMetadataPath;
    }

    public String getClientMetadataName() {
        return clientMetadataName;
    }

    public void setClientMetadataName(String clientMetadataName) {
        this.clientMetadataName = clientMetadataName;
    }

    public String getClientUri() {
        return clientUri;
    }

    public void setClientUri(String clientUri) {
        this.clientUri = clientUri;
    }

    public String getLogoUri() {
        return logoUri;
    }

    public void setLogoUri(String logoUri) {
        this.logoUri = logoUri;
    }

    public List<String> getRedirectUris() {
        return redirectUris;
    }

    public void setRedirectUris(List<String> redirectUris) {
        this.redirectUris = redirectUris == null ? new ArrayList<>() : new ArrayList<>(redirectUris);
    }
}
