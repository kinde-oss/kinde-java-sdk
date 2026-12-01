package com.kinde.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.kinde.agents.KindeAgentAuthContext;
import io.modelcontextprotocol.common.McpTransportContext;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class KindeMcpAuthTest {
    @Test
    void extractsKindeAuthContextForMcpHandlers() {
        KindeAgentAuthContext auth = new KindeAgentAuthContext(
                "access-token", "user", null, null, List.of("read:docs"), List.of(), List.of("offline"),
                "agent", 123L, Map.of());
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getAttribute(KindeAgentAuthContext.class.getName())).thenReturn(auth);

        McpTransportContext context = KindeMcpAuth.contextExtractor().extract(request);

        assertEquals(auth, KindeMcpAuth.getAuthContext(context));
        assertTrue(KindeMcpAuth.hasPermission(context, "read:docs"));
        assertFalse(KindeMcpAuth.hasPermission(context, "write:docs"));
    }

    @Test
    void failsClearlyWhenAuthenticationFilterWasNotInstalled() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        assertThrows(IllegalStateException.class, () -> KindeMcpAuth.contextExtractor().extract(request));
    }
}
