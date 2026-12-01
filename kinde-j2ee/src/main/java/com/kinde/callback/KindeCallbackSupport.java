package com.kinde.callback;

import com.kinde.KindeClientSession;
import com.kinde.authorization.AuthorizationCallback;
import com.kinde.authorization.AuthorizationUrl;
import com.kinde.constants.KindeAuthenticationAction;
import com.kinde.exceptions.InvalidStateException;
import com.kinde.exceptions.KindeCallbackException;
import com.kinde.exceptions.StepUpNotSupportedException;
import com.kinde.session.KindeRequestParameters;
import com.kinde.stepup.AcrValue;
import com.kinde.stepup.AuthenticationContext;
import com.kinde.token.KindeTokens;
import com.kinde.stepup.StepUpRequest;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Set;

import static com.kinde.constants.KindeJ2eeConstants.AUTHORIZATION_URL;
import static com.kinde.constants.KindeJ2eeConstants.KINDE_CALLBACK_ERROR;

/**
 * Callback validation and step-up helpers shared by the Kinde servlets and filters.
 */
public final class KindeCallbackSupport {

    private KindeCallbackSupport() {
    }

    /** The authorization request stored in the session, or null. */
    public static AuthorizationUrl pendingAuthorization(HttpServletRequest req) {
        Object pending = req.getSession().getAttribute(AUTHORIZATION_URL);
        return pending instanceof AuthorizationUrl ? (AuthorizationUrl) pending : null;
    }

    /** Whether the session holds an authorization request that is still waiting for its callback. */
    public static boolean isAwaitingCallback(AuthorizationUrl pending) {
        return pending != null && pending.getState() != null;
    }

    /**
     * Validates the {@code state} of a callback, and rejects the callback if it carries an
     * OAuth {@code error}.
     *
     * <p>On an OAuth error the pending request is marked as consumed, the session's tokens
     * are left untouched, and the typed {@link KindeCallbackException} is both set as the
     * {@link com.kinde.constants.KindeJ2eeConstants#KINDE_CALLBACK_ERROR} request attribute
     * and thrown as the root cause of a {@link ServletException}, so it can be mapped with an
     * {@code <error-page>} for its exception type.
     *
     * @throws ServletException if the state is missing or wrong, or the callback carries an error
     */
    public static void validateCallback(HttpServletRequest req, AuthorizationUrl pending) throws ServletException {
        try {
            AuthorizationCallback.validate(
                    pending,
                    req.getParameter("state"),
                    req.getParameter("error"),
                    req.getParameter("error_description"));
        } catch (InvalidStateException e) {
            throw new ServletException("Invalid state parameter on the authorization callback", e);
        } catch (KindeCallbackException e) {
            // The authorization response has arrived: this request is finished
            req.getSession().setAttribute(AUTHORIZATION_URL, pending.consumed());
            req.setAttribute(KINDE_CALLBACK_ERROR, e);
            throw new ServletException(e.getMessage(), e);
        }
    }

    /**
     * Starts a step-up authentication for the given requirement.
     *
     * @param acrValues required context ({@code mfa} / {@code phr}), or null
     * @param maxAge maximum age of the last authentication in seconds, as text, or null
     * @throws ServletException if the requirement is missing or invalid, or the Kinde
     *         environment does not support step-up
     */
    public static AuthorizationUrl startStepUp(KindeClientSession session, String acrValues, String maxAge)
            throws ServletException {
        try {
            StepUpRequest.Builder request = StepUpRequest.builder();
            if (acrValues != null && !acrValues.isBlank()) {
                request.acrValues(acrValues);
            }
            if (maxAge != null && !maxAge.isBlank()) {
                request.parameter(KindeRequestParameters.MAX_AGE, maxAge);
            }
            return session.stepUp(request.build());
        } catch (IllegalArgumentException | StepUpNotSupportedException e) {
            throw new ServletException("Cannot start step-up authentication: " + e.getMessage(), e);
        }
    }

    /** How the tokens from a callback compare with a step-up requirement. */
    public enum CallbackResult {
        /** The requirement is met. */
        MET,
        /**
         * The sign-in was recent enough when the request was sent, so Kinde had no reason to
         * prompt, but it became too old before the callback arrived. Starting the step-up again
         * makes Kinde prompt. A sign-in gives this result at most once: the restarted request is
         * sent when that sign-in is already too old.
         */
        EXPIRED_IN_FLIGHT,
        /** The requirement is not met, and asking again would not change that. */
        UNMET
    }

    /** Whether the request asked for a step-up, that is for {@code acr_values} or {@code max_age}. */
    public static boolean hasRequirement(AuthorizationUrl pending) {
        return pending != null && (pending.getAcrValues() != null || pending.getMaxAge() != null);
    }

    /**
     * Compares the tokens from a callback with a step-up requirement. Must be called before
     * anything from the callback is stored. A positive {@code max_age} is checked strictly; for
     * {@code max_age=0} see {@link AuthorizationUrl#effectiveMaxAge(Integer, Long, long)}.
     *
     * @param acrValues the required context, or null
     * @param maxAge the required maximum age in seconds, or null
     * @param pending the request the callback answers, used for the time it was sent
     * @param trustAuthTime whether {@code auth_time} can be trusted ({@code isMaxAgeSupported()})
     */
    public static CallbackResult checkCallback(KindeTokens tokens, String acrValues, Integer maxAge,
                                               AuthorizationUrl pending, boolean trustAuthTime) {
        return checkCallback(tokens, acrValues, maxAge, pending, trustAuthTime, Clock.systemUTC());
    }

    /**
     * Same as {@link #checkCallback(KindeTokens, String, Integer, AuthorizationUrl, boolean)},
     * reading the time from {@code clock}. The clock is read once.
     */
    public static CallbackResult checkCallback(KindeTokens tokens, String acrValues, Integer maxAge,
                                               AuthorizationUrl pending, boolean trustAuthTime, Clock clock) {
        if (tokens == null) {
            return CallbackResult.UNMET;
        }
        Instant now = clock.instant();
        Long requestedAt = pending == null ? null : pending.getRequestedAt();
        Integer allowedAge = AuthorizationUrl.effectiveMaxAge(maxAge, requestedAt, now.getEpochSecond());
        AcrValue requiredAcr = AcrValue.strongest(acrValues).orElse(null);
        AuthenticationContext context = tokens.getAuthenticationContext(trustAuthTime);
        if (context.satisfies(requiredAcr, allowedAge, Clock.fixed(now, ZoneOffset.UTC), 0)) {
            return CallbackResult.MET;
        }
        Long authTime = context.getAuthTime().orElse(null);
        boolean expiredInFlight = maxAge != null && maxAge > 0
                && requestedAt != null && authTime != null
                && context.satisfies(requiredAcr, null)
                && authTime <= requestedAt
                && requestedAt - authTime <= maxAge;
        return expiredInFlight ? CallbackResult.EXPIRED_IN_FLIGHT : CallbackResult.UNMET;
    }

    /** The exception for a callback whose tokens do not meet the requirement. */
    public static ServletException unmetRequirement(String acrValues, Integer maxAge) {
        return new ServletException("Step-up authentication completed, but the new tokens do not meet the requirement: acr_values="
                + acrValues + ", max_age=" + maxAge);
    }

    /**
     * A query parameter of the pending request's URL, or null. Used to carry values such as
     * {@code org_code} over to a restarted request, since the callback does not repeat them.
     */
    public static String pendingParameter(AuthorizationUrl pending, String name) {
        String query = pending == null || pending.getUrl() == null ? null : pending.getUrl().getQuery();
        if (query == null) {
            return null;
        }
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && name.equals(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8))) {
                return URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    /**
     * Starts a new authorization after Kinde reported {@code error=login_link_expired}.
     *
     * <p>For {@link KindeAuthenticationAction#STEP_UP} the restart is a step-up with the same
     * requirement, never an ordinary login: a plain sign-in must not stand in for the stronger
     * authentication that was asked for. A step-up with no known requirement is rejected.
     *
     * @param acrValues the required context of the step-up being restarted, or null
     * @param maxAge the required maximum age of the step-up being restarted, as text, or null
     */
    public static AuthorizationUrl restartAfterExpiredLink(KindeClientSession session, KindeAuthenticationAction action,
                                                           String acrValues, String maxAge) throws ServletException {
        if (action != KindeAuthenticationAction.STEP_UP) {
            return session.login();
        }
        if ((acrValues == null || acrValues.isBlank()) && (maxAge == null || maxAge.isBlank())) {
            throw new ServletException("Cannot restart step-up authentication after an expired login link: "
                    + "the step-up requirement is not known");
        }
        return startStepUp(session, acrValues, maxAge);
    }

    /**
     * Appends the parameters Kinde returned in {@code reauth_state} to an authorization URL.
     * They come from the browser, so the ones that tie the callback to this request
     * ({@code state}, {@code nonce} and the PKCE challenge) are dropped, and for a step-up also
     * those that would change the requirement or make it non-interactive ({@code acr_values},
     * {@code max_age}, {@code prompt}).
     */
    public static String appendReauthParameters(String authorizationUrl, String reauthParameters, KindeAuthenticationAction action) {
        if (reauthParameters == null) {
            return authorizationUrl;
        }
        StringBuilder url = new StringBuilder(authorizationUrl);
        char separator = authorizationUrl.contains("?") ? '&' : '?';
        for (String pair : reauthParameters.split("&")) {
            String name = pair.contains("=") ? pair.substring(0, pair.indexOf('=')) : pair;
            String decoded = URLDecoder.decode(name, StandardCharsets.UTF_8).trim().toLowerCase(Locale.ROOT);
            if (decoded.isEmpty() || REQUEST_BOUND.contains(decoded)
                    || (action == KindeAuthenticationAction.STEP_UP && STEP_UP_CONTROLLED.contains(decoded))) {
                continue;
            }
            url.append(separator).append(pair);
            separator = '&';
        }
        return url.toString();
    }

    private static final Set<String> REQUEST_BOUND = Set.of(
            "state", KindeRequestParameters.NONCE, "code_challenge", "code_challenge_method");

    private static final Set<String> STEP_UP_CONTROLLED = Set.of(
            KindeRequestParameters.ACR_VALUES, KindeRequestParameters.MAX_AGE, KindeRequestParameters.PROMPT);
}
