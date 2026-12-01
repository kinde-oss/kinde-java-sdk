package com.kinde.servlet;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kinde.agents.client.KindeClientMetadataDocument;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

public final class KindeClientMetadataServlet extends HttpServlet {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private transient Map<String, Object> metadata;

    @Override
    public void init(ServletConfig config) throws ServletException {
        super.init(config);
        List<String> redirectUris = Arrays.stream(value(config, "redirectUris", "").split(","))
                .map(String::trim)
                .filter(uri -> !uri.isEmpty())
                .toList();
        try {
            this.metadata = KindeClientMetadataDocument.build(
                    value(config, "clientMetadataUrl", null),
                    value(config, "clientName", null),
                    redirectUris,
                    value(config, "clientUri", null),
                    value(config, "logoUri", null));
        } catch (IllegalArgumentException exception) {
            throw new ServletException("Invalid CIMD document configuration", exception);
        }
    }

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setHeader("Cache-Control", "public, max-age=3600");
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        OBJECT_MAPPER.writeValue(response.getOutputStream(), metadata);
    }

    private static String value(ServletConfig config, String name, String fallback) {
        String value = config.getInitParameter(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
