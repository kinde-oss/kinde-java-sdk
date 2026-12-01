package com.kinde.spring.agent;

import com.kinde.agents.KindeAgentAuth;
import com.kinde.agents.KindeAgentAuthOptions;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@CrossOrigin
public final class KindeAgentAuthServerMetadataController {
    private final KindeAgentAuth agentAuth;

    public KindeAgentAuthServerMetadataController(KindeAgentAuth agentAuth) {
        this.agentAuth = agentAuth;
    }

    @GetMapping("/.well-known/oauth-authorization-server")
    public ResponseEntity<Map<String, Object>> authorizationServerMetadata() {
        KindeAgentAuthOptions options = agentAuth.getOptions();
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("issuer", options.getIssuer());
        metadata.put("authorization_endpoint", options.getIssuer() + "/authorize");
        metadata.put("token_endpoint", options.getIssuer() + "/token");
        metadata.put("registration_endpoint", options.getIssuer() + "/register");
        metadata.put("introspection_endpoint", options.getIntrospectionUrl());
        metadata.put("revocation_endpoint", options.getRevocationUrl());
        metadata.put("jwks_uri", options.getJwksUrl());
        metadata.put("response_types_supported", List.of("code"));
        metadata.put("grant_types_supported", List.of("authorization_code", "refresh_token"));
        metadata.put("token_endpoint_auth_methods_supported", List.of("client_secret_post", "none"));
        metadata.put("code_challenge_methods_supported", List.of("S256"));
        metadata.put("scopes_supported", options.getScopesSupported());
        metadata.put("resource_indicators_supported", true);
        metadata.put("client_id_metadata_document_supported", true);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(java.time.Duration.ofMinutes(5)))
                .body(metadata);
    }
}
