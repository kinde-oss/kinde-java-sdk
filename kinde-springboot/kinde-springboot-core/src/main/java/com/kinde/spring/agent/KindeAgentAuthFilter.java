package com.kinde.spring.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kinde.agents.KindeAgentAuth;
import com.kinde.agents.KindeAgentAuthContext;
import com.kinde.agents.KindeAgentAuthException;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

public final class KindeAgentAuthFilter extends OncePerRequestFilter {
    public static final String AUTH_CONTEXT_ATTRIBUTE = KindeAgentAuthContext.class.getName();
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private final KindeAgentAuth agentAuth;

    public KindeAgentAuthFilter(KindeAgentAuth agentAuth) {
        this.agentAuth = agentAuth;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String basePath = URI.create(agentAuth.getOptions().getResourceUrl()).getPath();
        if (basePath == null || basePath.isEmpty() || basePath.equals("/")) {
            return false;
        }
        String requestPath = request.getRequestURI().substring(request.getContextPath().length());
        return !requestPath.equals(basePath) && !requestPath.startsWith(basePath.endsWith("/") ? basePath : basePath + "/");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            filterChain.doFilter(request, response);
            return;
        }
        try {
            KindeAgentAuthContext context = agentAuth.verifyAuthorizationHeader(request.getHeader("Authorization"));
            request.setAttribute(AUTH_CONTEXT_ATTRIBUTE, context);
            List<SimpleGrantedAuthority> authorities = new ArrayList<>();
            context.getScopes().forEach(scope -> authorities.add(new SimpleGrantedAuthority("SCOPE_" + scope)));
            context.getPermissions().forEach(permission ->
                    authorities.add(new SimpleGrantedAuthority("PERMISSION_" + permission)));
            SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken(context, null, authorities));
            filterChain.doFilter(request, response);
        } catch (KindeAgentAuthException exception) {
            SecurityContextHolder.clearContext();
            response.setStatus(exception.getHttpStatus());
            if (exception.getHttpStatus() == HttpServletResponse.SC_UNAUTHORIZED) {
                response.setHeader("WWW-Authenticate", agentAuth.buildChallenge(exception));
            }
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            OBJECT_MAPPER.writeValue(response.getOutputStream(), java.util.Map.of(
                    "error", exception.getFailure() == KindeAgentAuthException.Failure.INVALID_TOKEN
                            ? "invalid_token" : "unauthorized"));
        }
    }
}
