package com.kinde.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kinde.agents.client.InMemoryKindeAgentStore;
import com.kinde.agents.client.KindeAgentAuthorizationRequiredException;
import com.kinde.agents.client.KindeAgentClient;
import com.kinde.agents.client.KindeAgentClientOptions;
import com.kinde.agents.client.KindeAgentToken;
import io.modelcontextprotocol.client.transport.HttpRequestSnapshot;
import io.modelcontextprotocol.common.McpTransportContext;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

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
    void retriesA401UsingTheFailedRequestsTokenEvenAfterAnotherRequest() throws Exception {
        KindeAgentClient client = mock(KindeAgentClient.class);
        when(client.coversResource(MCP)).thenReturn(true);
        when(client.getAccessToken()).thenReturn(token("access-token"), token("newer-access-token"));
        when(client.recoverFromUnauthorized("access-token", List.of(CHALLENGE))).thenReturn(true);
        KindeMcpClientAuth auth = new KindeMcpClientAuth(client);
        HttpRequestSnapshot failed = snapshot(customize(auth, MCP));
        customize(auth, MCP);

        assertTrue(auth.handle(failed, responseInfo(401, CHALLENGE), McpTransportContext.EMPTY));
        assertFalse(auth.handle(failed, responseInfo(403, CHALLENGE), McpTransportContext.EMPTY));
        verify(client).recoverFromUnauthorized("access-token", List.of(CHALLENGE));
    }

    @Test
    void doesNotRetryWhenUserAuthorizationIsRequired() throws Exception {
        KindeAgentClient client = mock(KindeAgentClient.class);
        when(client.coversResource(MCP)).thenReturn(true);
        when(client.recoverFromUnauthorized("access-token", List.of(CHALLENGE)))
                .thenThrow(new KindeAgentAuthorizationRequiredException("sign in"));

        HttpRequest request = HttpRequest.newBuilder(MCP).header("Authorization", "Bearer access-token").build();
        assertFalse(new KindeMcpClientAuth(client).handle(snapshot(request), responseInfo(401, CHALLENGE),
                McpTransportContext.EMPTY));
        verify(client, never()).getAccessToken();
    }

    @Test
    void exposesRequiredScopesWhenTransportReceivesAnInsufficientScopeChallenge() {
        KindeAgentClient client = new KindeAgentClient(
                KindeAgentClientOptions.builder()
                        .resourceUrl(MCP.toString()).redirectUri("http://127.0.0.1:8080/callback").build(),
                HttpClient.newHttpClient(), new InMemoryKindeAgentStore());
        var auth = new KindeMcpClientAuth(client);
        var request = snapshot(HttpRequest.newBuilder(MCP).build());
        var response = responseInfo(403, "Bearer error=\"insufficient_scope\", scope=\"offline tools:read\"");

        var error = assertThrows(UncheckedIOException.class, () -> Mono.from(
                auth.authorizationErrorHandler().handle(request, response, McpTransportContext.EMPTY)).block());
        var stepUp = assertInstanceOf(KindeAgentAuthorizationRequiredException.class, error.getCause());
        assertEquals(List.of("offline", "tools:read"), stepUp.getRequiredScopes());
    }

    private static HttpRequestSnapshot snapshot(HttpRequest request) {
        return new HttpRequestSnapshot(request.uri(), request.method(), request.headers());
    }

    private static HttpRequest customize(KindeMcpClientAuth auth, URI endpoint) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint);
        auth.customize(builder, "POST", endpoint, "{}", McpTransportContext.EMPTY);
        return builder.build();
    }

    private static KindeAgentToken token(String accessToken) {
        return new KindeAgentToken(accessToken, "refresh", Long.MAX_VALUE, "offline", "agent", null, "none");
    }

    private static HttpResponse.ResponseInfo responseInfo(int status, String challenge) {
        HttpResponse.ResponseInfo info = mock(HttpResponse.ResponseInfo.class);
        when(info.statusCode()).thenReturn(status);
        when(info.headers()).thenReturn(HttpHeaders.of(
                Map.of("WWW-Authenticate", List.of(challenge)), (name, value) -> true));
        return info;
    }
}
