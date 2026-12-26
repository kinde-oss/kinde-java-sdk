package com.kinde.filter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kinde.agents.KindeAgentAuth;
import com.kinde.agents.KindeAgentAuthContext;
import com.kinde.agents.KindeAgentAuthException;
import com.kinde.agents.KindeAgentAuthOptions;
import java.io.IOException;
import java.net.http.HttpClient;
import java.util.Arrays;
import java.util.List;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

public final class KindeAgentAuthFilter implements Filter {
    public static final String AUTH_CONTEXT_ATTRIBUTE = KindeAgentAuthContext.class.getName();
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private KindeAgentAuth agentAuth;

    public KindeAgentAuthFilter() {}

    KindeAgentAuthFilter(KindeAgentAuth agentAuth) {
        this.agentAuth = java.util.Objects.requireNonNull(agentAuth, "agentAuth");
    }

    @Override
    public void init(FilterConfig filterConfig) {
        if (agentAuth == null) {
            this.agentAuth = createAgentAuth(filterConfig);
        }
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest httpRequest = (HttpServletRequest) request;
        HttpServletResponse httpResponse = (HttpServletResponse) response;
        if ("OPTIONS".equalsIgnoreCase(httpRequest.getMethod())) {
            chain.doFilter(request, response);
            return;
        }
        try {
            KindeAgentAuthContext authContext =
                    agentAuth.verifyAuthorizationHeader(httpRequest.getHeader("Authorization"));
            httpRequest.setAttribute(AUTH_CONTEXT_ATTRIBUTE, authContext);
            chain.doFilter(request, response);
        } catch (KindeAgentAuthException exception) {
            httpResponse.setStatus(exception.getHttpStatus());
            if (exception.getHttpStatus() == HttpServletResponse.SC_UNAUTHORIZED) {
                httpResponse.setHeader("WWW-Authenticate", agentAuth.buildChallenge(exception));
            }
            httpResponse.setContentType("application/json");
            OBJECT_MAPPER.writeValue(httpResponse.getOutputStream(), java.util.Map.of(
                    "error", exception.getFailure() == KindeAgentAuthException.Failure.INVALID_TOKEN
                            ? "invalid_token" : "unauthorized"));
        }
    }

    private static KindeAgentAuth createAgentAuth(FilterConfig config) {
        List<String> scopes = Arrays.stream(value(config, "scopesSupported", "offline").split(","))
                .map(String::trim)
                .filter(scope -> !scope.isEmpty())
                .toList();
        KindeAgentAuthOptions options = KindeAgentAuthOptions.builder()
                .domain(value(config, "domain", null))
                .applicationClientId(value(config, "applicationClientId", null))
                .applicationClientSecret(value(config, "applicationClientSecret", null))
                .resourceUrl(value(config, "resourceUrl", null))
                .scopesSupported(scopes)
                .resourceName(value(config, "resourceName", null))
                .build();
        return new KindeAgentAuth(options, HttpClient.newHttpClient());
    }

    private static String value(FilterConfig config, String name, String fallback) {
        String value = config.getInitParameter(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
