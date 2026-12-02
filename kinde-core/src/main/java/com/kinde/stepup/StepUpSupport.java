package com.kinde.stepup;

import java.util.Collection;
import java.util.List;

/**
 * What a Kinde environment supports of step-up authentication, read from its OpenID discovery
 * document. The document can be up to an hour old after a plan change.
 */
public enum StepUpSupport {

    /** Kinde acts on {@code acr_values} and {@code max_age}. */
    FULL,

    /**
     * The plan of the Kinde business does not include {@code acr_values}: Kinde answers them with
     * {@code unmet_authentication_requirements}. It still acts on {@code max_age}, and
     * {@code auth_time} is when the user authenticated.
     */
    MAX_AGE_ONLY,

    /**
     * Step-up is turned off for the environment: Kinde ignores {@code acr_values} and
     * {@code max_age}, and {@code auth_time} may be the token's issue time.
     */
    NONE;

    private static final List<String> STEP_UP_CLAIMS = List.of("acr", "amr", "auth_time");

    /** Whether Kinde acts on {@code acr_values}. */
    public boolean acrValues() {
        return this == FULL;
    }

    /** Whether Kinde acts on {@code max_age}, and {@code auth_time} can be trusted. */
    public boolean maxAge() {
        return this != NONE;
    }

    /**
     * Reads the support from discovery metadata. Missing metadata gives {@link #NONE}.
     *
     * @param acrValuesSupported the document's {@code acr_values_supported}, or null
     * @param claimsSupported the document's {@code claims_supported}, or null
     */
    public static StepUpSupport fromDiscovery(Collection<?> acrValuesSupported, Collection<?> claimsSupported) {
        if (acrValuesSupported != null && !acrValuesSupported.isEmpty()) {
            return FULL;
        }
        return claimsSupported != null && claimsSupported.containsAll(STEP_UP_CLAIMS) ? MAX_AGE_ONLY : NONE;
    }
}
