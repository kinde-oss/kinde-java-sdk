package com.kinde.authorization;

import com.nimbusds.oauth2.sdk.pkce.CodeVerifier;
import lombok.Getter;

import java.net.URL;
import java.time.Instant;

/**
 * An authorization request that has been built and is waiting for its callback.
 *
 * <p>Keep it (for example in the HTTP session) until the callback arrives: it holds the PKCE
 * code verifier for the token exchange and the {@code state} the callback must echo. Validate
 * the callback with {@link AuthorizationCallback} before using its {@code code}.
 */
@Getter
public class AuthorizationUrl {
    private final URL url;
    private final CodeVerifier codeVerifier;
    /** The {@code state} sent with the request, or null if unknown or already consumed. */
    private final String state;
    /** The {@code acr_values} sent with the request, or null if none (step-up authentication). */
    private final String acrValues;
    /** The {@code max_age} sent with the request, or null if none (step-up authentication). */
    private final Integer maxAge;
    /**
     * When the request was built, in seconds since the epoch. With {@code max_age=0} the user
     * must authenticate after this moment.
     */
    private final Long requestedAt;
    /** The {@code nonce} sent with the request, or null if none, unknown or already consumed. */
    private final String nonce;

    public AuthorizationUrl(URL url, CodeVerifier codeVerifier) {
        this(url, codeVerifier, null, null, null);
    }

    public AuthorizationUrl(URL url, CodeVerifier codeVerifier, String state) {
        this(url, codeVerifier, state, null, null);
    }

    public AuthorizationUrl(URL url, CodeVerifier codeVerifier, String state, String acrValues, Integer maxAge) {
        this(url, codeVerifier, state, acrValues, maxAge, Instant.now().getEpochSecond());
    }

    public AuthorizationUrl(URL url, CodeVerifier codeVerifier, String state, String acrValues, Integer maxAge,
                            Long requestedAt) {
        this(url, codeVerifier, state, acrValues, maxAge, requestedAt, null);
    }

    public AuthorizationUrl(URL url, CodeVerifier codeVerifier, String state, String acrValues, Integer maxAge,
                            Long requestedAt, String nonce) {
        this.url = url;
        this.codeVerifier = codeVerifier;
        this.state = state;
        this.acrValues = acrValues;
        this.maxAge = maxAge;
        this.requestedAt = requestedAt;
        this.nonce = nonce;
    }

    /**
     * The age, in seconds, a callback for this request may allow at {@code nowEpochSeconds}.
     *
     * @return the allowed age, or null when the request has no {@code max_age}
     * @see #effectiveMaxAge(Integer, Long, long)
     */
    public Integer effectiveMaxAge(long nowEpochSeconds) {
        return effectiveMaxAge(maxAge, requestedAt, nowEpochSeconds);
    }

    /**
     * The age a callback may allow. A positive {@code maxAge} is returned unchanged. For
     * {@code max_age=0}, which asks for a fresh verification, it is the time since the request:
     * the callback always arrives a moment after the user verifies, and an authentication from
     * before the request is still too old.
     *
     * @param maxAge the required maximum age in seconds, or null for none
     * @param requestedAt when the request was sent, in seconds since the epoch, or null if unknown
     * @return the allowed age in seconds, or null when {@code maxAge} is null
     */
    public static Integer effectiveMaxAge(Integer maxAge, Long requestedAt, long nowEpochSeconds) {
        if (maxAge == null || maxAge != 0 || requestedAt == null) {
            return maxAge;
        }
        return (int) Math.min(Integer.MAX_VALUE, Math.max(0L, nowEpochSeconds - requestedAt));
    }

    /**
     * Returns a copy without the {@code state}, code verifier and nonce, to keep once the callback
     * has been handled. No later callback can match it, so a response cannot be replayed.
     */
    public AuthorizationUrl consumed() {
        return new AuthorizationUrl(url, null, null, acrValues, maxAge, requestedAt);
    }
}
