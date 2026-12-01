package com.kinde.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kinde.agents.client.KindeAgentAuthorizationRequiredException;
import com.kinde.agents.client.KindeAgentClient;
import com.kinde.agents.client.KindeAgentToken;
import io.modelcontextprotocol.common.McpTransportContext;
import java.net.URI;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class KindeMcpClientAuthTest {
    private static final URI MCP = URI.create("https://api.example.com/mcp");
    private static final String CHALLENGE = "Bearer error=\"invalid_token\"";

    @Test
    void addsTheBearerTokenOnlyForTheConfiguredResource() throws Exception {
        KindeAgentClient client = mock(KindeAgentClient.class);
        when(client.coversResource(MCP)).thenReturn(true);
        when(client.getAccessToken()).thenReturn(token("access-token"));
        KindeMcpClientAuth auth = new KindeMcpClientAuth(client);

        HttpRequest covered = customize(auth, MCP);
        HttpRequest other = customize(auth, URI.create("https://other.example.com/mcp"));

        assertEquals("Bearer access-token", covered.headers().firstValue("Authorization").orElseThrow());
        assertTrue(other.headers().firstValue("Authorization").isEmpty());
    }

    @Test
    void sendsNoTokenWhenAuthorizationIsRequired() throws Exception {
        KindeAgentClient client = mock(KindeAgentClient.class);
        when(client.coversResource(MCP)).thenReturn(true);
        when(client.getAccessToken()).thenThrow(new KindeAgentAuthorizationRequiredException("sign in"));

        HttpRequest request = customize(new KindeMcpClientAuth(client), MCP);

        assertTrue(request.headers().firstValue("Authorization").isEmpty());
    }

    @Test
    void retriesAn401OnlyWhenTheClientRecoveredWithTheRejectedToken() throws Exception {
        KindeAgentClient client = mock(KindeAgentClient.class);
        when(client.coversResource(MCP)).thenReturn(true);
        when(client.getAccessToken()).thenReturn(token("access-token"));
        when(client.recoverFromUnauthorized("access-token", List.of(CHALLENGE))).thenReturn(true);
        KindeMcpClientAuth auth = new KindeMcpClientAuth(client);
        customize(auth, MCP);

        assertTrue(auth.handle(responseInfo(401), McpTransportContext.EMPTY));
        assertFalse(auth.handle(responseInfo(403), McpTransportContext.EMPTY));
        verify(client).recoverFromUnauthorized("access-token", List.of(CHALLENGE));
    }

    @Test
    void doesNotRetryWhenUserAuthorizationIsRequired() throws Exception {
        KindeAgentClient client = mock(KindeAgentClient.class);
        when(client.recoverFromUnauthorized(any(), any()))
                .thenThrow(new KindeAgentAuthorizationRequiredException("sign in"));

        assertFalse(new KindeMcpClientAuth(client).handle(responseInfo(401), McpTransportContext.EMPTY));
        verify(client, never()).getAccessToken();
    }

    private static HttpRequest customize(KindeMcpClientAuth auth, URI endpoint) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint);
        auth.customize(builder, "POST", endpoint, "{}", McpTransportContext.EMPTY);
        return builder.build();
    }

    private static KindeAgentToken token(String accessToken) {
        return new KindeAgentToken(accessToken, "refresh", Long.MAX_VALUE, "offline", "agent", null, "none");
    }

    private static HttpResponse.ResponseInfo responseInfo(int status) {
        HttpResponse.ResponseInfo info = mock(HttpResponse.ResponseInfo.class);
        when(info.statusCode()).thenReturn(status);
        when(info.headers()).thenReturn(HttpHeaders.of(
                Map.of("WWW-Authenticate", List.of(CHALLENGE)), (name, value) -> true));
        return info;
    }
}
