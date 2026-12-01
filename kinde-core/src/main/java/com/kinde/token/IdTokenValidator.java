package com.kinde.token;

import com.kinde.exceptions.InvalidIdTokenException;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.ParseException;
import java.time.Clock;
import java.util.Date;
import java.util.List;

/**
 * Checks that an ID token from the token endpoint was issued by this Kinde environment, to this
 * client, for this login (OpenID Connect Core 3.1.3.7). The signature is not verified here: the
 * token comes straight from the token endpoint over TLS.
 */
public final class IdTokenValidator {

    /** Clock tolerance, in seconds, when checking the expiry. */
    private static final long LEEWAY_SECONDS = 60;

    private IdTokenValidator() {
    }

    /**
     * @param idToken the serialized ID token
     * @param issuer the issuer from the environment's discovery document
     * @param clientId the client the token must be issued to
     * @param nonce the nonce sent with the login, or null if it is not known (for example a
     *        login started before an upgrade, or an application that keeps only the URL and
     *        code verifier); the nonce is then not checked
     * @throws InvalidIdTokenException if any check fails
     */
    public static void validate(String idToken, String issuer, String clientId, String nonce, Clock clock) {
        JWTClaimsSet claims;
        String tokenNonce;
        try {
            claims = SignedJWT.parse(idToken).getJWTClaimsSet();
            tokenNonce = claims.getStringClaim("nonce");
        } catch (ParseException e) {
            throw new InvalidIdTokenException("Invalid ID token: it could not be parsed", e);
        }
        if (issuer == null || claims.getIssuer() == null
                || !withoutTrailingSlash(issuer).equals(withoutTrailingSlash(claims.getIssuer()))) {
            throw new InvalidIdTokenException("Invalid ID token: it was not issued by the configured Kinde environment");
        }
        List<String> audience = claims.getAudience();
        if (clientId == null || audience == null || !audience.contains(clientId)) {
            throw new InvalidIdTokenException("Invalid ID token: it was not issued to this client");
        }
        Date expiry = claims.getExpirationTime();
        if (expiry == null || expiry.toInstant().plusSeconds(LEEWAY_SECONDS).isBefore(clock.instant())) {
            throw new InvalidIdTokenException("Invalid ID token: it has expired");
        }
        if (nonce != null && (tokenNonce == null || !MessageDigest.isEqual(
                nonce.getBytes(StandardCharsets.UTF_8), tokenNonce.getBytes(StandardCharsets.UTF_8)))) {
            throw new InvalidIdTokenException("Invalid ID token: its nonce is not the one sent with this login");
        }
    }

    private static String withoutTrailingSlash(String value) {
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }
}
