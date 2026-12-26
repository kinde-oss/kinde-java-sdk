package com.kinde.spring.agent;

import com.kinde.agents.KindeAgentAuth;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@CrossOrigin
public final class KindeAgentAuthMetadataController {
    private final KindeAgentAuth agentAuth;

    public KindeAgentAuthMetadataController(KindeAgentAuth agentAuth) {
        this.agentAuth = agentAuth;
    }

    @GetMapping({
            "/.well-known/oauth-protected-resource",
            "/.well-known/oauth-protected-resource/**"
    })
    public ResponseEntity<?> protectedResourceMetadata() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(java.time.Duration.ofHours(1)))
                .body(agentAuth.getMetadata());
    }
}
