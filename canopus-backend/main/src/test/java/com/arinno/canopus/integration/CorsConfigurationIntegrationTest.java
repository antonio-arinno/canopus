package com.arinno.canopus.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
    "app.jwt.secret=Y2Fub3B1cy1jaS10ZXN0LXNlY3JldC0zMi1ieXRlcyE=",
    "CORS_ALLOWED_ORIGINS=https://first.example, https://second.example",
    "DB_URL=jdbc:h2:mem:canopus_prod_config_test;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "DB_USERNAME=sa",
    "DB_PASSWORD=",
    "FLYWAY_USERNAME=migrator",
    "FLYWAY_PASSWORD=migration-password",
    "spring.datasource.driver-class-name=org.h2.Driver",
    "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
    "spring.jpa.hibernate.ddl-auto=create-drop",
    "spring.flyway.enabled=false",
    "logging.file.name="
})
@AutoConfigureMockMvc
@ActiveProfiles("prod")
class CorsConfigurationIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private Environment environment;

    @Test
    void productionProfileUsesConfiguredDatabaseAndDisablesSqlLogging() {
        assertThat(environment.getProperty("spring.datasource.url"))
            .isEqualTo("jdbc:h2:mem:canopus_prod_config_test;MODE=MySQL;DB_CLOSE_DELAY=-1");
        assertThat(environment.getProperty("spring.jpa.show-sql")).isEqualTo("false");
        assertThat(environment.getProperty("server.address")).isEqualTo("127.0.0.1");
    }

    @Test
    void allowsConfiguredOrigins() throws Exception {
        for (String origin : new String[] {"https://first.example", "https://second.example"}) {
            mockMvc.perform(options("/user")
                    .header("Origin", origin)
                    .header("Access-Control-Request-Method", "GET"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", origin));
        }
    }

    @Test
    void rejectsUnconfiguredOrigin() throws Exception {
        mockMvc.perform(options("/user")
                .header("Origin", "https://other.example")
                .header("Access-Control-Request-Method", "GET"))
            .andExpect(status().isForbidden())
            .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }

    @Test
    void acceptsSameOriginHttpsBehindProxy() throws Exception {
        mockMvc.perform(get("/actuator/health")
                .header("Host", "canopus.example:8443")
                .header("Origin", "https://canopus.example:8443")
                .header("X-Forwarded-Host", "canopus.example:8443")
                .header("X-Forwarded-Proto", "https")
                .header("X-Forwarded-Port", "8443"))
            .andExpect(status().isOk());
    }

    @Test
    void acceptsSameOriginViaSshTunnelOnDifferentPort() throws Exception {
        mockMvc.perform(get("/actuator/health")
                .header("Host", "localhost:8081")
                .header("Origin", "http://localhost:8081")
                .header("X-Forwarded-Host", "localhost:8081")
                .header("X-Forwarded-Proto", "http"))
            .andExpect(status().isOk());
    }
}
