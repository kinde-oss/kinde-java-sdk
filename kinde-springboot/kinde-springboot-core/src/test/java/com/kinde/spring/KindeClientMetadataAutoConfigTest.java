package com.kinde.spring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.kinde.agents.KindeAgentAuth;
import com.kinde.spring.agent.KindeClientMetadataController;
import com.kinde.spring.agent.KindeAgentAuthProperties;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.mock.env.MockEnvironment;

class KindeClientMetadataAutoConfigTest {
    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(KindeAgentAuthAutoConfig.class, KindeClientMetadataAutoConfig.class))
            .withPropertyValues(
                    "kinde.agent-auth.client-metadata-url=https://agent.example.com/app/oauth/client.json",
                    "kinde.agent-auth.client-metadata-path=/oauth/client.json",
                    "kinde.agent-auth.client-metadata-name=Agent",
                    "kinde.agent-auth.redirect-uris[0]=https://agent.example.com/app/callback",
                    "server.servlet.context-path=/app");

    @Test
    void publishesCimdWithoutResourceServerAndAccountsForServletContext() {
        runner.run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(KindeClientMetadataController.class)
                    .doesNotHaveBean(KindeAgentAuth.class);
            assertEquals("https://agent.example.com/app/oauth/client.json",
                    context.getBean(KindeClientMetadataController.class).clientMetadataDocument().getBody().get("client_id"));
        });
    }

    @Test
    void rejectsIncorrectPublicPath() {
        runner.withPropertyValues("server.servlet.context-path=/different")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void springBindsTheDocumentedEnvironmentVariable() {
        var environment = new MockEnvironment();
        environment.getPropertySources().addFirst(new SystemEnvironmentPropertySource(
                "systemEnvironment", Map.of("KINDE_AGENTAUTH_VERIFICATION", "jwt")));
        var properties = Binder.get(environment)
                .bind("kinde.agent-auth", Bindable.of(KindeAgentAuthProperties.class)).get();
        assertEquals("jwt", properties.getVerification());
    }

    @Test
    void springBindsUnderscoreSeparatedEnvironmentVariable() {
        var environment = new MockEnvironment();
        environment.getPropertySources().addFirst(new SystemEnvironmentPropertySource(
                "systemEnvironment", Map.of("KINDE_AGENT_AUTH_VERIFICATION", "jwt")));
        var properties = Binder.get(environment)
                .bind("kinde.agent-auth", Bindable.of(KindeAgentAuthProperties.class)).get();
        assertEquals("jwt", properties.getVerification());
    }
}
