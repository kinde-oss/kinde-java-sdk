package com.kinde.spring;

import com.kinde.spring.agent.KindeAgentAuthProperties;
import com.kinde.spring.agent.KindeClientMetadataController;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(prefix = "kinde.agent-auth", name = "client-metadata-url")
@EnableConfigurationProperties(KindeAgentAuthProperties.class)
public class KindeClientMetadataAutoConfig {
    @Bean
    @ConditionalOnMissingBean
    KindeClientMetadataController kindeClientMetadataController(
            KindeAgentAuthProperties properties, @Value("${server.servlet.context-path:}") String contextPath,
            @Value("${spring.mvc.servlet.path:/}") String servletPath) {
        return new KindeClientMetadataController(properties, contextPath, servletPath);
    }
}
