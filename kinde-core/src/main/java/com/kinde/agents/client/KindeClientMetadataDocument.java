package com.kinde.agents.client;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class KindeClientMetadataDocument {
    private KindeClientMetadataDocument() {
    }

    public static Map<String, Object> build(
            String clientId,
            String clientName,
            List<String> redirectUris,
            String clientUri,
            String logoUri) {
        URI documentUri = validateClientId(clientId);
        if (clientName == null || clientName.isBlank()) {
            throw new IllegalArgumentException("clientName is required");
        }
        if (redirectUris == null || redirectUris.isEmpty()) {
            throw new IllegalArgumentException("At least one redirect URI is required");
        }
        for (String value : redirectUris) {
            validateRedirectUri(value, documentUri);
        }

        Map<String, Object> document = new LinkedHashMap<>();
        document.put("client_id", clientId);
        document.put("client_name", clientName);
        if (clientUri != null) {
            document.put("client_uri", clientUri);
        }
        if (logoUri != null) {
            document.put("logo_uri", logoUri);
        }
        document.put("redirect_uris", List.copyOf(redirectUris));
        document.put("grant_types", List.of("authorization_code", "refresh_token"));
        document.put("response_types", List.of("code"));
        document.put("token_endpoint_auth_method", "none");
        return Map.copyOf(document);
    }

    private static URI validateClientId(String clientId) {
        if (clientId == null || clientId.isBlank()) {
            throw new IllegalArgumentException("clientId is required");
        }
        URI uri = URI.create(clientId);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getRawPath() == null || uri.getRawPath().isBlank() || uri.getRawPath().equals("/")
                || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("clientId must be an https document URL with a non-root path");
        }
        return uri;
    }

    private static void validateRedirectUri(String value, URI documentUri) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("redirectUri cannot be blank");
        }
        URI uri = URI.create(value);
        if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("redirectUri must not contain user info or a fragment");
        }
        boolean httpsSameHost = "https".equalsIgnoreCase(uri.getScheme())
                && documentUri.getHost().equalsIgnoreCase(uri.getHost());
        boolean loopback = "http".equalsIgnoreCase(uri.getScheme())
                && ("localhost".equalsIgnoreCase(uri.getHost())
                || "127.0.0.1".equals(uri.getHost())
                || "[::1]".equals(uri.getHost()));
        if (!httpsSameHost && !loopback) {
            throw new IllegalArgumentException(
                    "redirectUri must use https on the CIMD host or http on localhost/127.0.0.1/[::1]");
        }
    }
}
