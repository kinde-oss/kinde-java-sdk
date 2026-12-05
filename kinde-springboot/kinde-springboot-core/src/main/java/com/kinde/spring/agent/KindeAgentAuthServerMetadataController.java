package com.kinde.spring.agent;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kinde.agents.KindeAgentAuth;
import com.kinde.agents.KindeAgentAuthOptions;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@CrossOrigin
public final class KindeAgentAuthServerMetadataController {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private final KindeAgentAuth agentAuth;
    private final HttpClient httpClient;

    public KindeAgentAuthServerMetadataController(KindeAgentAuth agentAuth) {
        this(agentAuth, HttpClient.newHttpClient());
    }

    public KindeAgentAuthServerMetadataController(KindeAgentAuth agentAuth, HttpClient httpClient) {
        this.agentAuth = Objects.requireNonNull(agentAuth, "agentAuth");
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
    }

    @GetMapping("/.well-known/oauth-authorization-server")
    public ResponseEntity<Map<String, Object>> authorizationServerMetadata() {
        KindeAgentAuthOptions options = agentAuth.getOptions();
        HttpRequest request = HttpRequest.newBuilder(URI.create(options.getAuthorizationServerMetadataUrl()))
                .timeout(options.getRequestTimeout())
                .GET()
                .build();
        try {
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != HttpStatus.OK.value()) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_GATEWAY,
                        "Kinde authorization server metadata returned HTTP " + response.statusCode());
            }
            Map<String, Object> metadata =
                    OBJECT_MAPPER.readValue(response.body(), new TypeReference<>() { });
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.maxAge(java.time.Duration.ofMinutes(5)))
                    .body(metadata);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE, "Kinde authorization server metadata is unavailable", exception);
        } catch (IOException exception) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY, "Could not retrieve Kinde authorization server metadata", exception);
        }
    }
}
