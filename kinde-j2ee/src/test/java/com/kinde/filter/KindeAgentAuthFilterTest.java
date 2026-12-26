package com.kinde.filter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kinde.agents.KindeAgentAuth;
import com.kinde.agents.KindeAgentAuthContext;
import com.kinde.agents.KindeAgentAuthException;
import com.kinde.agents.KindeAgentAuthOptions;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Before;
import org.junit.Test;

public class KindeAgentAuthFilterTest {
    private static final String RESOURCE = "https://api.example.com/mcp";
    private final KindeAgentAuthContext context = new KindeAgentAuthContext(
            "valid-token", "user-123", null, null, List.of("tools:read"), List.of(), List.of("offline"),
            "agent-client", 0, Map.of());
    private HttpServletRequest request;
    private HttpServletResponse response;
    private FilterChain chain;
    private KindeAgentAuthFilter filter;
    private ByteArrayOutputStream responseBody;
    private AtomicInteger verificationCount;

    @Before
    public void setUp() throws IOException {
        verificationCount = new AtomicInteger();
        KindeAgentAuth auth = new KindeAgentAuth(
                KindeAgentAuthOptions.builder()
                        .domain("https://tenant.kinde.com")
                        .applicationClientId("application-client")
                        .applicationClientSecret("application-secret")
                        .resourceUrl(RESOURCE)
                        .build(),
                token -> {
                    verificationCount.incrementAndGet();
                    if ("valid-token".equals(token)) {
                        return context;
                    }
                    if ("unavailable".equals(token)) {
                        throw new KindeAgentAuthException(
                                KindeAgentAuthException.Failure.AUTHORIZATION_SERVER_UNAVAILABLE,
                                "Kinde is unavailable");
                    }
                    throw new KindeAgentAuthException(
                            KindeAgentAuthException.Failure.INVALID_TOKEN, "Invalid token");
                });
        filter = new KindeAgentAuthFilter(auth);
        request = mock(HttpServletRequest.class);
        response = mock(HttpServletResponse.class);
        chain = mock(FilterChain.class);
        responseBody = new ByteArrayOutputStream();
        when(request.getMethod()).thenReturn("GET");
        when(response.getOutputStream()).thenReturn(new ServletOutputStream() {
            @Override
            public void write(int value) {
                responseBody.write(value);
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setWriteListener(WriteListener listener) {}
        });
    }

    @Test
    public void propagatesVerifiedContextAndContinuesTheChain() throws Exception {
        when(request.getHeader("Authorization")).thenReturn("Bearer valid-token");

        filter.doFilter(request, response, chain);

        verify(request).setAttribute(KindeAgentAuthFilter.AUTH_CONTEXT_ATTRIBUTE, context);
        verify(chain).doFilter(request, response);
        assertEquals(1, verificationCount.get());
    }

    @Test
    public void missingAndInvalidTokensReturnUnauthorizedChallenges() throws Exception {
        filter.doFilter(request, response, chain);
        verify(response).setHeader(eq("WWW-Authenticate"), anyString());

        when(request.getHeader("Authorization")).thenReturn("Bearer invalid-token");
        filter.doFilter(request, response, chain);

        verify(response, org.mockito.Mockito.times(2))
                .setHeader(eq("WWW-Authenticate"), anyString());
        verify(response, org.mockito.Mockito.times(2)).setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        verify(chain, never()).doFilter(request, response);
        assertTrue(responseBody.toString(java.nio.charset.StandardCharsets.UTF_8).contains("unauthorized"));
    }

    @Test
    public void introspectionFailuresReturnServiceUnavailableWithoutChallenge() throws Exception {
        when(request.getHeader("Authorization")).thenReturn("Bearer unavailable");

        filter.doFilter(request, response, chain);

        verify(response).setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        verify(response, never()).setHeader(eq("WWW-Authenticate"), anyString());
        verify(chain, never()).doFilter(request, response);
    }

    @Test
    public void optionsRequestsPassThroughWithoutTokenVerification() throws Exception {
        when(request.getMethod()).thenReturn("OPTIONS");

        filter.doFilter(request, response, chain);

        verify(chain).doFilter(request, response);
        assertEquals(0, verificationCount.get());
        verify(response, never()).setStatus(anyInt());
    }
}
