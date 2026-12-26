package com.kinde.spring;

import com.kinde.agents.client.KindeAgentClient;
import com.kinde.spring.agent.KindeAgentClientCallbackController;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;

@AutoConfiguration
@ConditionalOnClass(KindeAgentClient.class)
@ConditionalOnBean(KindeAgentClient.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class KindeAgentClientAutoConfig {
    @Bean
    KindeAgentClientCallbackController kindeAgentClientCallbackController(KindeAgentClient agentClient) {
        return new KindeAgentClientCallbackController(agentClient);
    }
}
