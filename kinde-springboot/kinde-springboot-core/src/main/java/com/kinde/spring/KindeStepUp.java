package com.kinde.spring;

import com.kinde.stepup.AcrValue;
import com.kinde.stepup.AuthenticationContext;
import com.kinde.stepup.StepUp;
import com.kinde.stepup.StepUpSupport;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthentication;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;

import java.util.Collection;
import java.util.Map;

/**
 * Step-up authentication (RFC 9470) checks for Spring Security.
 *
 * <p>Protect an API route so that it needs MFA no older than five minutes:
 *
 * <pre>{@code
 * boolean maxAgeSupported = KindeStepUp.isMaxAgeSupported(
 *         clientRegistrationRepository.findByRegistrationId("kinde"));
 * http.authorizeHttpRequests(requests -> requests
 *         .requestMatchers("/api/transfers/**").access(KindeStepUp.requires(AcrValue.MFA, 300, maxAgeSupported))
 *         .anyRequest().authenticated());
 * }</pre>
 *
 * <p>or check inside a controller with {@link #require(Jwt, AcrValue, Integer, boolean)}. Both
 * read the {@code acr} and {@code auth_time} claims of the token Spring Security has already
 * verified, on every request. When the check fails on a resource server configured by the
 * Kinde starter, the response is the RFC 9470 challenge (see
 * {@link KindeStepUpAccessDeniedHandler}).
 *
 * <p>Every check takes {@code maxAgeSupported}: whether {@code auth_time} can be trusted in the
 * Kinde environment (see {@link #isMaxAgeSupported}). When false, {@code auth_time} may be the
 * token's issue time instead of the last active authentication, so it is left out and no
 * {@code maxAge} requirement is met. It does not depend on the plan of the Kinde business;
 * requesting {@code acr_values} does (see {@link #isStepUpSupported}).
 */
public final class KindeStepUp {

    private KindeStepUp() {
    }

    /**
     * What the Kinde environment of a client registration supports, read from the discovery
     * document Spring resolved for its issuer. A registration without discovery metadata (for
     * example one with hand-written endpoints) gives {@link StepUpSupport#NONE}. Spring reads
     * the document once, so a plan change shows after a restart.
     */
    public static StepUpSupport stepUpSupport(ClientRegistration registration) {
        if (registration == null) {
            return StepUpSupport.NONE;
        }
        Map<String, Object> metadata = registration.getProviderDetails().getConfigurationMetadata();
        return StepUpSupport.fromDiscovery(
                collection(metadata.get("acr_values_supported")), collection(metadata.get("claims_supported")));
    }

    private static Collection<?> collection(Object value) {
        return value instanceof Collection ? (Collection<?>) value : null;
    }

    /** Whether {@code acr_values} can be requested, which depends on the plan of the Kinde business. */
    public static boolean isStepUpSupported(ClientRegistration registration) {
        return stepUpSupport(registration).acrValues();
    }

    /** Whether {@code max_age} can be requested and {@code auth_time} can be trusted. */
    public static boolean isMaxAgeSupported(ClientRegistration registration) {
        return stepUpSupport(registration).maxAge();
    }

    /** How the caller authenticated, from a verified access token. */
    public static AuthenticationContext authenticationContext(Jwt jwt, boolean maxAgeSupported) {
        return AuthenticationContext.fromClaims(null, jwt == null ? null : jwt.getClaims(), maxAgeSupported);
    }

    /** How the signed-in user authenticated, from their ID token. */
    public static AuthenticationContext authenticationContext(OidcUser user, boolean maxAgeSupported) {
        Map<String, Object> claims = user == null || user.getIdToken() == null ? null : user.getIdToken().getClaims();
        return AuthenticationContext.fromClaims(claims, null, maxAgeSupported);
    }

    /**
     * How the current authentication was performed. Supports JWT and opaque-token
     * (introspection) resource-server authentications and OIDC logins; anything else gives
     * an empty context.
     */
    public static AuthenticationContext authenticationContext(Authentication authentication, boolean maxAgeSupported) {
        if (authentication == null || !authentication.isAuthenticated()) {
            return AuthenticationContext.empty();
        }
        Object principal = authentication.getPrincipal();
        if (principal instanceof Jwt) {
            return authenticationContext((Jwt) principal, maxAgeSupported);
        }
        if (principal instanceof OidcUser) {
            return authenticationContext((OidcUser) principal, maxAgeSupported);
        }
        if (authentication instanceof BearerTokenAuthentication) {
            return AuthenticationContext.fromClaims(
                    null, ((BearerTokenAuthentication) authentication).getTokenAttributes(), maxAgeSupported);
        }
        return AuthenticationContext.empty();
    }

    /**
     * Requires the access token to carry the given authentication context.
     *
     * @param requiredAcr required context, or null. {@link AcrValue#PHR} also meets {@link AcrValue#MFA}.
     * @param maxAge maximum age of the last authentication in seconds, or null
     * @param maxAgeSupported whether {@code auth_time} can be trusted (see {@link #isMaxAgeSupported})
     * @throws InsufficientUserAuthenticationException if the requirement is not met
     */
    public static void require(Jwt jwt, AcrValue requiredAcr, Integer maxAge, boolean maxAgeSupported) {
        require(authenticationContext(jwt, maxAgeSupported), requiredAcr, maxAge);
    }

    /**
     * Requires the signed-in user to have authenticated with the given context.
     *
     * @param maxAgeSupported whether {@code auth_time} can be trusted (see {@link #isMaxAgeSupported})
     * @throws InsufficientUserAuthenticationException if the requirement is not met
     */
    public static void require(OidcUser user, AcrValue requiredAcr, Integer maxAge, boolean maxAgeSupported) {
        require(authenticationContext(user, maxAgeSupported), requiredAcr, maxAge);
    }

    static void require(AuthenticationContext context, AcrValue requiredAcr, Integer maxAge) {
        if (!context.satisfies(requiredAcr, maxAge)) {
            throw new InsufficientUserAuthenticationException(requiredAcr, maxAge);
        }
    }

    static void validateRequirement(AcrValue requiredAcr, Integer maxAge) {
        if (requiredAcr == null && maxAge == null) {
            throw new IllegalArgumentException("A step-up requirement needs an acr value, a max age, or both");
        }
        if (maxAge != null) {
            StepUp.normalizeMaxAge(maxAge);
        }
    }

    /**
     * An authorization manager for {@code authorizeHttpRequests(...).access(...)} that requires
     * an authenticated caller with the given authentication context.
     *
     * <p>An unauthenticated caller is denied in the usual way. An authenticated caller whose
     * context is too weak or too old is rejected with an
     * {@link InsufficientUserAuthenticationException}.
     *
     * @param maxAgeSupported whether {@code auth_time} can be trusted (see {@link #isMaxAgeSupported})
     * @throws IllegalArgumentException if neither a context nor a maximum age is given, or
     *         {@code maxAge} is negative
     */
    public static AuthorizationManager<RequestAuthorizationContext> requires(
            AcrValue requiredAcr, Integer maxAge, boolean maxAgeSupported) {
        validateRequirement(requiredAcr, maxAge);
        return (authentication, context) -> {
            Authentication current = authentication.get();
            if (current == null || !current.isAuthenticated()) {
                return new AuthorizationDecision(false);
            }
            require(authenticationContext(current, maxAgeSupported), requiredAcr, maxAge);
            return new AuthorizationDecision(true);
        };
    }
}
