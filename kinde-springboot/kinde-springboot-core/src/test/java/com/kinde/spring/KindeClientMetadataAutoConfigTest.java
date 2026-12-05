package com.kinde.spring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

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
    void servesMetadataUnderDispatcherServletPrefix() {
        for (String servletPath : new String[] {"/api", "/api/"}) {
            runner.withPropertyValues(
                    "spring.mvc.servlet.path=" + servletPath,
                    "kinde.agent-auth.client-metadata-url=https://agent.example.com/app/api/oauth/client.json")
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        var mvc = MockMvcBuilders.standaloneSetup(context.getBean(KindeClientMetadataController.class))
                                .addPlaceholderValue("kinde.agent-auth.client-metadata-path", "/oauth/client.json")
                                .build();
                        mvc.perform(get("/app/api/oauth/client.json").contextPath("/app").servletPath("/api"))
                                .andExpect(status().isOk());
                    });
        }
    }

    @Test
    void servesMetadataUnderRootDispatcherServlet() {
        for (String servletPath : new String[] {"", "/"}) {
            runner.withPropertyValues("spring.mvc.servlet.path=" + servletPath)
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        var mvc = MockMvcBuilders.standaloneSetup(context.getBean(KindeClientMetadataController.class))
                                .addPlaceholderValue("kinde.agent-auth.client-metadata-path", "/oauth/client.json")
                                .build();
                        mvc.perform(get("/app/oauth/client.json").contextPath("/app"))
                                .andExpect(status().isOk());
                    });
        }
    }

    @Test
    void rejectsPublicPathMissingDispatcherServletPrefix() {
        runner.withPropertyValues("spring.mvc.servlet.path=/api")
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
