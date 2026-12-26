package com.kinde.spring.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kinde.agents.KindeAgentAuth;
import com.kinde.agents.KindeAgentAuthOptions;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;

class KindeAgentAuthServerMetadataControllerTest {
    @Test
    void forwardsKindeMetadataWithoutAssumingTenantCapabilities() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn("""
                {"issuer":"https://tenant.kinde.com/oauth2/agents/app-id",
                 "client_id_metadata_document_supported":false}
                """);
        when(httpClient.sendAsync(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(CompletableFuture.completedFuture(response));
        KindeAgentAuth auth = auth();
        KindeAgentAuthServerMetadataController controller =
                new KindeAgentAuthServerMetadataController(auth, httpClient);

        var result = controller.authorizationServerMetadata();

        ArgumentCaptor<HttpRequest> request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).sendAsync(request.capture(), any(HttpResponse.BodyHandler.class));
        assertEquals(auth.getOptions().getAuthorizationServerMetadataUrl(),
                request.getValue().uri().toString());
        assertEquals("https://tenant.kinde.com/oauth2/agents/app-id", result.getBody().get("issuer"));
        assertFalse((Boolean) result.getBody().get("client_id_metadata_document_supported"));
    }

    @Test
    void reportsKindeMetadataFailureAsBadGateway() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(503);
        when(httpClient.sendAsync(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(CompletableFuture.completedFuture(response));
        KindeAgentAuthServerMetadataController controller =
                new KindeAgentAuthServerMetadataController(auth(), httpClient);

        ResponseStatusException exception =
                assertThrows(ResponseStatusException.class, controller::authorizationServerMetadata);

        assertEquals(502, exception.getStatusCode().value());
    }

    @Test
    void rejectsNullMetadataDocumentAsBadGateway() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn("null");
        when(httpClient.sendAsync(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(CompletableFuture.completedFuture(response));
        KindeAgentAuthServerMetadataController controller =
                new KindeAgentAuthServerMetadataController(auth(), httpClient);

        ResponseStatusException exception =
                assertThrows(ResponseStatusException.class, controller::authorizationServerMetadata);

        assertEquals(502, exception.getStatusCode().value());
    }

    @Test
    void cancelsAnExchangeThatStallsAfterReceivingResponseHeaders() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        CompletableFuture<HttpResponse<String>> exchange = new CompletableFuture<>();
        when(httpClient.sendAsync(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenAnswer(invocation -> {
                    @SuppressWarnings("unchecked")
                    HttpResponse.BodyHandler<String> bodyHandler = invocation.getArgument(1);
                    var responseInfo = mock(HttpResponse.ResponseInfo.class);
                    when(responseInfo.statusCode()).thenReturn(200);
                    when(responseInfo.headers()).thenReturn(HttpHeaders.of(Map.of(), (name, value) -> true));
                    when(responseInfo.version()).thenReturn(HttpClient.Version.HTTP_1_1);
                    var subscriber = bodyHandler.apply(responseInfo);
                    assertFalse(subscriber.getBody().toCompletableFuture().isDone());
                    return exchange;
                });
        KindeAgentAuthServerMetadataController controller =
                new KindeAgentAuthServerMetadataController(auth(Duration.ofMillis(30)), httpClient);

        ResponseStatusException exception =
                assertThrows(ResponseStatusException.class, controller::authorizationServerMetadata);

        assertEquals(504, exception.getStatusCode().value());
        assertTrue(exchange.isCancelled());
    }

    private static KindeAgentAuth auth() {
        return auth(Duration.ofSeconds(5));
    }

    private static KindeAgentAuth auth(Duration requestTimeout) {
        return new KindeAgentAuth(
                KindeAgentAuthOptions.builder()
                        .domain("https://tenant.kinde.com")
                        .applicationClientId("app-id")
                        .applicationClientSecret("app-secret")
                        .resourceUrl("https://api.example.com/mcp")
                        .requestTimeout(requestTimeout)
                        .build(),
                token -> null);
    }

}
