package com.kinde.spring.agent;

import com.kinde.agents.client.KindeClientMetadataDocument;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@CrossOrigin
public final class KindeClientMetadataController {
    private final Map<String, Object> document;

    public KindeClientMetadataController(KindeAgentAuthProperties properties) {
        this(properties, "", "");
    }

    public KindeClientMetadataController(KindeAgentAuthProperties properties, String contextPath) {
        this(properties, contextPath, "");
    }

    @Autowired
    public KindeClientMetadataController(KindeAgentAuthProperties properties,
            @Value("${server.servlet.context-path:}") String contextPath,
            @Value("${spring.mvc.servlet.path:/}") String servletPath) {
        String servletPrefix = servletPath.endsWith("/")
                ? servletPath.substring(0, servletPath.length() - 1) : servletPath;
        String metadataPath = URI.create(properties.getClientMetadataUrl()).getRawPath();
        if (!metadataPath.equals(contextPath + servletPrefix + properties.getClientMetadataPath())) {
            throw new IllegalArgumentException(
                    "client-metadata-url path must equal the servlet context path plus DispatcherServlet prefix"
                            + " plus client-metadata-path");
        }
        this.document = KindeClientMetadataDocument.build(
                properties.getClientMetadataUrl(),
                properties.getClientMetadataName(),
                properties.getRedirectUris() == null ? List.of() : properties.getRedirectUris(),
                properties.getClientUri(),
                properties.getLogoUri());
    }

    @GetMapping("${kinde.agent-auth.client-metadata-path:/oauth/client-metadata.json}")
    public ResponseEntity<Map<String, Object>> clientMetadataDocument() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(java.time.Duration.ofHours(1)).cachePublic())
                .body(document);
    }
}
