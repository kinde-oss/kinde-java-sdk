package com.kinde.spring.agent;

import com.kinde.agents.client.KindeAgentAuthorizationRequiredException;
import com.kinde.agents.client.KindeAgentClient;
import java.io.IOException;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public final class KindeAgentClientCallbackController {
    private final KindeAgentClient agentClient;

    public KindeAgentClientCallbackController(KindeAgentClient agentClient) {
        this.agentClient = agentClient;
    }

    @GetMapping("${kinde.agent-client.callback-path:/oauth/callback}")
    public ResponseEntity<?> callback(
            @RequestParam(name = "code", required = false) String code,
            @RequestParam(name = "state", required = false) String state,
            @RequestParam(name = "iss", required = false) String iss,
            @RequestParam(name = "error", required = false) String error) {
        if (error != null) {
            return ResponseEntity.badRequest().body(Map.of("error", "Authorization was not completed"));
        }
        try {
            agentClient.completeAuthorization(code, state, iss);
            return ResponseEntity.ok()
                    .contentType(MediaType.TEXT_HTML)
                    .body("<!doctype html><title>Connected</title>You can close this window.");
        } catch (IllegalArgumentException exception) {
            return ResponseEntity.badRequest().body(Map.of("error", "Invalid authorization response"));
        } catch (KindeAgentAuthorizationRequiredException exception) {
            return ResponseEntity.badRequest().body(Map.of("error", "Start authorization again"));
        } catch (IOException exception) {
            return ResponseEntity.status(502).body(Map.of("error", "Kinde token exchange failed"));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return ResponseEntity.status(503).body(Map.of("error", "Kinde token exchange was interrupted"));
        }
    }
}
