package com.kinde.agents;

import java.util.Collections;
import java.util.List;
import java.util.Map;

public final class KindeAgentAuthContext {
    private final String token;
    private final String userId;
    private final String email;
    private final String orgCode;
    private final List<String> permissions;
    private final List<String> roles;
    private final List<String> scopes;
    private final String clientId;
    private final long expiresAt;
    private final Map<String, Object> claims;

    public KindeAgentAuthContext(
            String token,
            String userId,
            String email,
            String orgCode,
            List<String> permissions,
            List<String> roles,
            List<String> scopes,
            String clientId,
            long expiresAt,
            Map<String, Object> claims) {
        this.token = token;
        this.userId = userId;
        this.email = email;
        this.orgCode = orgCode;
        this.permissions = List.copyOf(permissions);
        this.roles = List.copyOf(roles);
        this.scopes = List.copyOf(scopes);
        this.clientId = clientId;
        this.expiresAt = expiresAt;
        this.claims = Collections.unmodifiableMap(claims);
    }

    public String getToken() {
        return token;
    }

    public String getUserId() {
        return userId;
    }

    public String getEmail() {
        return email;
    }

    public String getOrgCode() {
        return orgCode;
    }

    public List<String> getPermissions() {
        return permissions;
    }

    public List<String> getRoles() {
        return roles;
    }

    public List<String> getScopes() {
        return scopes;
    }

    public String getClientId() {
        return clientId;
    }

    public long getExpiresAt() {
        return expiresAt;
    }

    public Map<String, Object> getClaims() {
        return claims;
    }

    public boolean hasPermission(String permission) {
        return permissions.contains(permission);
    }
}
