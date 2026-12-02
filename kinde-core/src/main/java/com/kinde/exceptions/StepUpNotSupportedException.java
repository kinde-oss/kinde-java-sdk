package com.kinde.exceptions;

/**
 * Thrown when a step-up asks for something the Kinde environment does not support; nothing is
 * sent. Either the plan of the Kinde business does not include {@code acr_values} (a step-up
 * with only {@code max_age} still works), or step-up is turned off for the environment (start
 * a login with {@code prompt=login} to force a fresh sign-in). See
 * {@link com.kinde.stepup.StepUpSupport}.
 */
public class StepUpNotSupportedException extends IllegalStateException {

    public StepUpNotSupportedException(String message) {
        super(message);
    }
}
