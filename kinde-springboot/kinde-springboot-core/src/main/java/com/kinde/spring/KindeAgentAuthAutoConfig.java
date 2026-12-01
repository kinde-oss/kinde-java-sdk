package com.kinde.spring;

import com.kinde.agents.KindeAgentAuth;
import com.kinde.agents.KindeAgentAuthOptions;
import com.kinde.spring.agent.KindeAgentAuthFilter;
import com.kinde.spring.agent.KindeAgentAuthMetadataController;
import com.kinde.spring.agent.KindeAgentAuthProperties;
import com.kinde.spring.agent.KindeAgentAuthServerMetadataController;
import com.kinde.spring.agent.KindeAgentAuthSpring;
import com.kinde.spring.agent.KindeClientMetadataController;
import java.net.http.HttpClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.jwt.JwtDecoder;

@AutoConfiguration
@ConditionalOnClass(KindeAgentAuth.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(prefix = "kinde.agent-auth", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(KindeAgentAuthProperties.class)
public class KindeAgentAuthAutoConfig {
    @Bean
    @ConditionalOnMissingBean
    KindeAgentAuth kindeAgentAuth(KindeAgentAuthProperties properties, ObjectProvider<JwtDecoder> jwtDecoders) {
        KindeAgentAuthOptions options = properties.toOptions();
        if ("jwt".equalsIgnoreCase(properties.getVerification())) {
            JwtDecoder jwtDecoder = jwtDecoders.getIfAvailable();
            if (jwtDecoder == null) {
                throw new IllegalStateException(
                        "JWT verification requires the existing Spring Security JwtDecoder configuration");
            }
            return new KindeAgentAuth(options, KindeAgentAuthSpring.jwtTokenVerifier(jwtDecoder, options));
        }
        if (!"introspection".equalsIgnoreCase(properties.getVerification())) {
            throw new IllegalArgumentException("kinde.agent-auth.verification must be introspection or jwt");
        }
        return new KindeAgentAuth(options, HttpClient.newHttpClient());
    }

    @Bean
    @ConditionalOnMissingBean
    KindeAgentAuthFilter kindeAgentAuthFilter(KindeAgentAuth agentAuth) {
        return new KindeAgentAuthFilter(agentAuth);
    }

    @Bean
    FilterRegistrationBean<KindeAgentAuthFilter> kindeAgentAuthFilterRegistration(
            KindeAgentAuthFilter filter) {
        FilterRegistrationBean<KindeAgentAuthFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    @Bean
    @ConditionalOnMissingBean
    KindeAgentAuthMetadataController kindeAgentAuthMetadataController(
            KindeAgentAuth agentAuth) {
        return new KindeAgentAuthMetadataController(agentAuth);
    }

    @Bean
    @ConditionalOnProperty(prefix = "kinde.agent-auth", name = "authorization-server-metadata-enabled", havingValue = "true")
    KindeAgentAuthServerMetadataController kindeAgentAuthServerMetadataController(KindeAgentAuth agentAuth) {
        return new KindeAgentAuthServerMetadataController(agentAuth);
    }

    @Bean
    @ConditionalOnProperty(prefix = "kinde.agent-auth", name = "client-metadata-url")
    KindeClientMetadataController kindeClientMetadataController(KindeAgentAuthProperties properties) {
        return new KindeClientMetadataController(properties);
    }

}
