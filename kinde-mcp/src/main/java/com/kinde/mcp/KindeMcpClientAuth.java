package com.kinde.mcp;

import com.kinde.agents.client.KindeAgentAuthorizationRequiredException;
import com.kinde.agents.client.KindeAgentClient;
import io.modelcontextprotocol.client.transport.HttpRequestSnapshot;
import io.modelcontextprotocol.client.transport.customizer.McpHttpClientTransportAuthorizationErrorHandler;
import io.modelcontextprotocol.client.transport.customizer.McpSyncHttpClientRequestCustomizer;
import io.modelcontextprotocol.common.McpTransportContext;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Objects;

/**
 * Connects {@link KindeAgentClient} to the official Java MCP client transport: adds the agent's bearer token
 * to requests for the configured resource and refreshes it once when the server answers {@code 401}.
 *
 * <pre>{@code
 * KindeMcpClientAuth auth = new KindeMcpClientAuth(agentClient);
 * HttpClientStreamableHttpTransport.builder(baseUrl)
 *         .endpoint("/mcp")
 *         .httpRequestCustomizer(auth)
 *         .authorizationErrorHandler(auth.authorizationErrorHandler())
 *         .build();
 * }</pre>
 *
 * User sign-in still runs through {@link KindeAgentClient#beginAuthorization()} before connecting.
 */
public final class KindeMcpClientAuth implements McpSyncHttpClientRequestCustomizer {
    private final KindeAgentClient client;

    public KindeMcpClientAuth(KindeAgentClient client) {
        this.client = Objects.requireNonNull(client, "client");
    }

    @Override
    public void customize(
            HttpRequest.Builder builder,
            String method,
            URI endpoint,
            String body,
            McpTransportContext context) {
        if (!client.coversResource(endpoint)) {
            return;
        }
        try {
            String accessToken = client.getAccessToken().accessToken();
            builder.setHeader("Authorization", "Bearer " + accessToken);
        } catch (KindeAgentAuthorizationRequiredException exception) {
            // Send the request without a token; the server's 401 tells the caller to authorize.
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while obtaining the agent token", exception);
        }
    }

    public McpHttpClientTransportAuthorizationErrorHandler authorizationErrorHandler() {
        return McpHttpClientTransportAuthorizationErrorHandler.fromSync(this::handle);
    }

    boolean handle(HttpRequestSnapshot request, HttpResponse.ResponseInfo response, McpTransportContext context) {
        if (!client.coversResource(request.requestUri())) {
            return false;
        }
        var challenges = response.headers().allValues("WWW-Authenticate");
        if (response.statusCode() == 403) {
            var stepUp = client.insufficientScope(challenges);
            if (stepUp != null) {
                throw new UncheckedIOException(stepUp);
            }
            return false;
        }
        String header = request.headers().firstValue("Authorization").orElse("");
        if (response.statusCode() != 401 || !header.startsWith("Bearer ") || header.length() == 7) {
            return false;
        }
        try {
            return client.recoverFromUnauthorized(header.substring(7), challenges);
        } catch (KindeAgentAuthorizationRequiredException exception) {
            return false;
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
