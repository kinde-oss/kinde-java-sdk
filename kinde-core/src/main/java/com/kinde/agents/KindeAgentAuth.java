package com.kinde.agents;

import java.net.http.HttpClient;
import java.util.Objects;

public final class KindeAgentAuth {
    private final KindeAgentAuthOptions options;
    private final KindeTokenVerifier tokenVerifier;
    private final KindeProtectedResourceMetadata metadata;

    public KindeAgentAuth(KindeAgentAuthOptions options, HttpClient httpClient) {
        this(options, new KindeIntrospectionTokenVerifier(options, httpClient));
    }

    public KindeAgentAuth(KindeAgentAuthOptions options, KindeTokenVerifier tokenVerifier) {
        this.options = Objects.requireNonNull(options, "options");
        this.tokenVerifier = Objects.requireNonNull(tokenVerifier, "tokenVerifier");
        this.metadata = new KindeProtectedResourceMetadata(options);
    }

    public KindeAgentAuthOptions getOptions() {
        return options;
    }

    public KindeProtectedResourceMetadata getMetadata() {
        return metadata;
    }

    public KindeAgentAuthContext verifyToken(String token) throws KindeAgentAuthException {
        if (token == null || token.isBlank()) {
            throw new KindeAgentAuthException(
                    KindeAgentAuthException.Failure.MISSING_TOKEN, "Bearer token is required");
        }
        return tokenVerifier.verify(token);
    }

    public KindeAgentAuthContext verifyAuthorizationHeader(String authorizationHeader)
            throws KindeAgentAuthException {
        if (authorizationHeader == null || authorizationHeader.isBlank()) {
            throw new KindeAgentAuthException(
                    KindeAgentAuthException.Failure.MISSING_TOKEN, "Bearer token is required");
        }
        int separator = authorizationHeader.indexOf(' ');
        if (separator != 6 || !authorizationHeader.regionMatches(true, 0, "Bearer", 0, 6)) {
            throw new KindeAgentAuthException(
                    KindeAgentAuthException.Failure.INVALID_TOKEN, "Malformed bearer authorization header");
        }
        int tokenStart = separator + 1;
        while (tokenStart < authorizationHeader.length() && authorizationHeader.charAt(tokenStart) == ' ') {
            tokenStart++;
        }
        String token = authorizationHeader.substring(tokenStart);
        if (token.isEmpty() || token.chars().anyMatch(Character::isWhitespace)) {
            throw new KindeAgentAuthException(
                    KindeAgentAuthException.Failure.INVALID_TOKEN, "Malformed bearer authorization header");
        }
        return verifyToken(token);
    }

    public String buildChallenge(KindeAgentAuthException exception) {
        if (exception.getFailure() == KindeAgentAuthException.Failure.MISSING_TOKEN) {
            return KindeAuthChallenge.missingToken(options.getProtectedResourceMetadataUrl());
        }
        if (exception.getFailure() == KindeAgentAuthException.Failure.INVALID_TOKEN) {
            return KindeAuthChallenge.invalidToken(options.getProtectedResourceMetadataUrl());
        }
        return null;
    }

    public boolean hasPermission(KindeAgentAuthContext context, String permission) {
        return context != null && context.hasPermission(permission);
    }
}
