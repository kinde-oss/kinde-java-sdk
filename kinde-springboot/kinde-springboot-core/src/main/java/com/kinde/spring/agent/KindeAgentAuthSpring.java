package com.kinde.spring.agent;

import com.kinde.agents.KindeAgentAuthContext;
import com.kinde.agents.KindeAgentAuthException;
import com.kinde.agents.KindeAgentAuthOptions;
import com.kinde.agents.KindeTokenVerifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

public final class KindeAgentAuthSpring {
    private KindeAgentAuthSpring() {
    }

    public static KindeTokenVerifier jwtTokenVerifier(JwtDecoder jwtDecoder, KindeAgentAuthOptions options) {
        return token -> {
            Jwt jwt;
            try {
                jwt = jwtDecoder.decode(token);
            } catch (BadJwtException exception) {
                throw invalidToken(exception);
            } catch (JwtException exception) {
                throw new KindeAgentAuthException(
                        KindeAgentAuthException.Failure.AUTHORIZATION_SERVER_UNAVAILABLE,
                        "JWT verification service is unavailable", exception);
            }
            List<String> audience = jwt.getAudience();
            if (!"RS256".equals(jwt.getHeaders().get("alg"))
                    || jwt.getIssuer() == null || !options.getDomain().equals(jwt.getIssuer().toString())
                    || audience == null || !audience.contains(options.getResourceUrl())
                    || jwt.getExpiresAt() == null
                    || jwt.getExpiresAt().getEpochSecond()
                    < java.time.Instant.now().minus(options.getClockTolerance()).getEpochSecond()) {
                throw invalidToken(null);
            }
            Map<String, Object> claims = jwt.getClaims();
            return new KindeAgentAuthContext(
                    token,
                    jwt.getSubject(),
                    stringClaim(claims.get("email")),
                    stringClaim(claims.get("org_code")),
                    listClaim(claims.get("permissions")),
                    roleClaim(claims.get("roles")),
                    scopeClaim(claims.get("scope"), claims.get("scp")),
                    stringClaim(claims.getOrDefault("azp", claims.get("client_id"))),
                    jwt.getExpiresAt().getEpochSecond(),
                    claims);
        };
    }

    private static KindeAgentAuthException invalidToken(Throwable cause) {
        return cause == null
                ? new KindeAgentAuthException(
                        KindeAgentAuthException.Failure.INVALID_TOKEN, "The access token is invalid")
                : new KindeAgentAuthException(
                        KindeAgentAuthException.Failure.INVALID_TOKEN, "The access token is invalid", cause);
    }

    private static String stringClaim(Object value) {
        return value == null ? null : value.toString();
    }

    private static List<String> listClaim(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().filter(item -> item != null).map(Object::toString).toList();
        }
        return Collections.emptyList();
    }

    private static List<String> roleClaim(Object value) {
        List<String> roles = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object role : list) {
                if (role instanceof Map<?, ?> map && map.get("key") != null) {
                    roles.add(map.get("key").toString());
                }
            }
        }
        return roles;
    }

    private static List<String> scopeClaim(Object scope, Object scp) {
        if (scope instanceof String value && !value.isBlank()) {
            return List.of(value.trim().split("\\s+"));
        }
        return listClaim(scp);
    }
}
