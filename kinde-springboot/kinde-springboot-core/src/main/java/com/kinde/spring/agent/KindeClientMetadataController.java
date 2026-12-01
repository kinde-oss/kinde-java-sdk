package com.kinde.spring.agent;

import com.kinde.agents.client.KindeClientMetadataDocument;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@CrossOrigin
public final class KindeClientMetadataController {
    private final KindeAgentAuthProperties properties;

    public KindeClientMetadataController(KindeAgentAuthProperties properties) {
        this.properties = properties;
        String metadataPath = URI.create(properties.getClientMetadataUrl()).getRawPath();
        if (!metadataPath.equals(properties.getClientMetadataPath())) {
            throw new IllegalArgumentException(
                    "kinde.agent-auth.client-metadata-path must equal the path in client-metadata-url");
        }
    }

    @GetMapping("${kinde.agent-auth.client-metadata-path:/oauth/client-metadata.json}")
    public ResponseEntity<Map<String, Object>> clientMetadataDocument() {
        Map<String, Object> document = KindeClientMetadataDocument.build(
                properties.getClientMetadataUrl(),
                properties.getClientMetadataName(),
                properties.getRedirectUris() == null ? List.of() : properties.getRedirectUris(),
                properties.getClientUri(),
                properties.getLogoUri());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(java.time.Duration.ofHours(1)).cachePublic())
                .body(document);
    }
}
