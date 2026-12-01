package com.kinde.filter;

import com.kinde.constants.KindeAuthenticationAction;
import com.kinde.stepup.StepUp;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;

import java.io.IOException;

import static com.kinde.constants.KindeJ2eeConstants.ACR_VALUES;
import static com.kinde.constants.KindeJ2eeConstants.MAX_AGE;

/**
 * Protects resources that need a stronger or more recent authentication than an ordinary
 * sign-in (step-up authentication, RFC 9470).
 *
 * <p>Configure the requirement with the {@code acr_values} ({@code mfa} or {@code phr}) and/or
 * {@code max_age} (seconds, at least {@value #MIN_MAX_AGE_SECONDS}) init parameters:
 *
 * <pre>{@code
 * <filter>
 *   <filter-name>KindeStepUpFilter</filter-name>
 *   <filter-class>com.kinde.filter.KindeStepUpFilter</filter-class>
 *   <init-param><param-name>acr_values</param-name><param-value>mfa</param-value></init-param>
 *   <init-param><param-name>max_age</param-name><param-value>300</param-value></init-param>
 * </filter>
 * }</pre>
 *
 * <p>The session's tokens are checked on every request. When they don't meet the requirement
 * the user is redirected to Kinde, which asks only for what is missing. A redirect discards
 * the body of a POST, so check the requirement before showing a form rather than on its
 * submission. If the user cannot meet the requirement, a {@link ServletException} is thrown
 * whose root cause is an {@link com.kinde.exceptions.UnmetAuthenticationRequirementsException}.
 */
public class KindeStepUpFilter extends KindeAuthenticationFilter {

    /** The smallest {@code max_age} this filter accepts, in seconds. */
    public static final int MIN_MAX_AGE_SECONDS = 30;

    private String acrValues;
    private Integer maxAge;

    @Override
    public void init(FilterConfig filterConfig) throws ServletException {
        try {
            String acr = filterConfig.getInitParameter(ACR_VALUES);
            this.acrValues = acr == null || acr.isBlank() ? null : StepUp.normalizeAcrValues(acr);
            String age = StepUp.normalizeMaxAgeParameter(filterConfig.getInitParameter(MAX_AGE));
            this.maxAge = age == null ? null : Integer.valueOf(age);
        } catch (IllegalArgumentException e) {
            throw new ServletException("Invalid KindeStepUpFilter configuration: " + e.getMessage(), e);
        }
        if (this.acrValues == null && this.maxAge == null) {
            throw new ServletException("KindeStepUpFilter requires the acr_values and/or max_age init parameter");
        }
        if (this.maxAge != null && this.maxAge < MIN_MAX_AGE_SECONDS) {
            // The sign-in would be too old again by the time the user is back on the page, so
            // a successful step-up would start the next one
            throw new ServletException("KindeStepUpFilter requires max_age to be at least " + MIN_MAX_AGE_SECONDS
                    + " seconds, got " + this.maxAge + ". Use KindeStepUpServlet with max_age=0 for a one-off verification");
        }
    }

    @Override
    public void doFilter(ServletRequest servletRequest, ServletResponse servletResponse, FilterChain filterChain) throws IOException, ServletException {
        doFilter(servletRequest, servletResponse, filterChain, KindeAuthenticationAction.STEP_UP, acrValues, maxAge);
    }
}
