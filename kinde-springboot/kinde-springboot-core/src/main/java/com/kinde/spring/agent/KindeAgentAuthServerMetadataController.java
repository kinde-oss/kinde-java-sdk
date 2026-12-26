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
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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
            HttpResponse<String> response = sendWithDeadline(request, options.getRequestTimeout());
            if (response.statusCode() != HttpStatus.OK.value()) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_GATEWAY,
                        "Kinde authorization server metadata returned HTTP " + response.statusCode());
            }
            Map<String, Object> metadata =
                    OBJECT_MAPPER.readValue(response.body(), new TypeReference<>() { });
            if (metadata == null) {
                throw new IOException("Kinde authorization server metadata must be a JSON object");
            }
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.maxAge(java.time.Duration.ofMinutes(5)))
                    .body(metadata);
        } catch (HttpTimeoutException exception) {
            throw new ResponseStatusException(
                    HttpStatus.GATEWAY_TIMEOUT, "Kinde authorization server metadata timed out", exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE, "Kinde authorization server metadata is unavailable", exception);
        } catch (IOException exception) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY, "Could not retrieve Kinde authorization server metadata", exception);
        }
    }

    private HttpResponse<String> sendWithDeadline(HttpRequest request, Duration timeout)
            throws IOException, InterruptedException {
        CompletableFuture<HttpResponse<String>> exchange =
                httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        try {
            return exchange.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException exception) {
            exchange.cancel(true);
            throw new HttpTimeoutException("Kinde authorization server metadata response timed out");
        } catch (InterruptedException exception) {
            exchange.cancel(true);
            throw exception;
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof IOException ioException) {
                throw ioException;
            }
            if (cause instanceof InterruptedException interruptedException) {
                throw interruptedException;
            }
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new IOException("Could not retrieve Kinde authorization server metadata", cause);
        }
    }
}
