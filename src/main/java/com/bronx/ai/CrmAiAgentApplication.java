package com.bronx.ai;

import org.springframework.ai.vectorstore.pgvector.autoconfigure.PgVectorStoreAutoConfiguration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication(exclude = {
        UserDetailsServiceAutoConfiguration.class,
        PgVectorStoreAutoConfiguration.class
})
@ConfigurationPropertiesScan
@EnableScheduling
public class CrmAiAgentApplication {

    public static void main(String[] args) {
        SpringApplication.run(CrmAiAgentApplication.class, args);
    }
}
