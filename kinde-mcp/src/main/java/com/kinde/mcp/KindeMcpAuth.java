package com.kinde.mcp;

import com.kinde.agents.KindeAgentAuthContext;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpTransportContextExtractor;
import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;

public final class KindeMcpAuth {
    public static final String AUTH_CONTEXT_KEY = "kinde.auth";

    private KindeMcpAuth() {
    }

    public static McpTransportContextExtractor<HttpServletRequest> contextExtractor() {
        return request -> {
            Object value = request.getAttribute(KindeAgentAuthContext.class.getName());
            if (!(value instanceof KindeAgentAuthContext authContext)) {
                throw new IllegalStateException(
                        "Kinde agent authentication must run before the MCP transport context extractor");
            }
            return McpTransportContext.create(Map.of(AUTH_CONTEXT_KEY, authContext));
        };
    }

    public static KindeAgentAuthContext getAuthContext(McpTransportContext context) {
        Object value = context.get(AUTH_CONTEXT_KEY);
        if (!(value instanceof KindeAgentAuthContext authContext)) {
            throw new IllegalStateException("No Kinde agent authentication context is available");
        }
        return authContext;
    }

    public static boolean hasPermission(McpTransportContext context, String permission) {
        return getAuthContext(context).hasPermission(permission);
    }
}
