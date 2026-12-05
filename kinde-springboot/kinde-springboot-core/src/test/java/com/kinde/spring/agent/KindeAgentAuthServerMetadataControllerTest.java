package com.kinde.spring.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kinde.agents.KindeAgentAuth;
import com.kinde.agents.KindeAgentAuthOptions;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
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
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);
        KindeAgentAuth auth = auth();
        KindeAgentAuthServerMetadataController controller =
                new KindeAgentAuthServerMetadataController(auth, httpClient);

        var result = controller.authorizationServerMetadata();

        ArgumentCaptor<HttpRequest> request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(request.capture(), any(HttpResponse.BodyHandler.class));
        assertEquals(auth.getOptions().getAuthorizationServerMetadataUrl(),
                request.getValue().uri().toString());
        assertEquals("https://tenant.kinde.com/oauth2/agents/app-id", result.getBody().get("issuer"));
        assertEquals(false, result.getBody().get("client_id_metadata_document_supported"));
    }

    @Test
    void reportsKindeMetadataFailureAsBadGateway() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(503);
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);
        KindeAgentAuthServerMetadataController controller =
                new KindeAgentAuthServerMetadataController(auth(), httpClient);

        ResponseStatusException exception =
                assertThrows(ResponseStatusException.class, controller::authorizationServerMetadata);

        assertEquals(502, exception.getStatusCode().value());
    }

    private static KindeAgentAuth auth() {
        return new KindeAgentAuth(
                KindeAgentAuthOptions.builder()
                        .domain("https://tenant.kinde.com")
                        .applicationClientId("app-id")
                        .applicationClientSecret("app-secret")
                        .resourceUrl("https://api.example.com/mcp")
                        .build(),
                token -> null);
    }
}
