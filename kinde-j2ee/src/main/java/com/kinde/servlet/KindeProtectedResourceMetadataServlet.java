package com.kinde.servlet;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kinde.agents.KindeAgentAuth;
import com.kinde.agents.KindeAgentAuthOptions;
import java.io.IOException;
import java.net.http.HttpClient;
import java.util.Arrays;
import java.util.List;
import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

public final class KindeProtectedResourceMetadataServlet extends HttpServlet {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private transient KindeAgentAuth agentAuth;

    @Override
    public void init(ServletConfig config) throws ServletException {
        super.init(config);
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
        this.agentAuth = new KindeAgentAuth(options, HttpClient.newHttpClient());
    }

    @Override
    protected void doOptions(HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Access-Control-Allow-Origin", "*");
        response.setHeader("Access-Control-Allow-Methods", "GET, OPTIONS");
        response.setHeader("Access-Control-Allow-Headers", "Authorization, Content-Type");
        response.setHeader("Access-Control-Expose-Headers", "WWW-Authenticate");
        response.setStatus(HttpServletResponse.SC_NO_CONTENT);
    }

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setHeader("Access-Control-Allow-Origin", "*");
        response.setHeader("Access-Control-Expose-Headers", "WWW-Authenticate");
        response.setHeader("Cache-Control", "max-age=3600");
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        OBJECT_MAPPER.writeValue(response.getOutputStream(), agentAuth.getMetadata());
    }

    private static String value(ServletConfig config, String name, String fallback) {
        String value = config.getInitParameter(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
