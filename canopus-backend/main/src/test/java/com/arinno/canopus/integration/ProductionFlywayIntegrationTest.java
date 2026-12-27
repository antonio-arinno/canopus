package com.arinno.canopus.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.DriverManager;
import java.sql.SQLException;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(properties = {
    "app.jwt.secret=Y2Fub3B1cy1jaS10ZXN0LXNlY3JldC0zMi1ieXRlcyE=",
    "DB_USERNAME=sa",
    "DB_PASSWORD=",
    "FLYWAY_USERNAME=migrator",
    "FLYWAY_PASSWORD=migration-password",
    "spring.datasource.driver-class-name=org.h2.Driver",
    "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
    "spring.jpa.hibernate.ddl-auto=create-drop",
    "spring.flyway.locations=classpath:db/test-migration",
    "logging.file.name="
})
@ActiveProfiles("prod")
class ProductionFlywayIntegrationTest {

    @Autowired
    private DataSource dataSource;

    @Autowired
    private Flyway flyway;

    @DynamicPropertySource
    static void configureDatabase(DynamicPropertyRegistry registry) throws SQLException {
        String url = "jdbc:h2:mem:production_flyway_test;MODE=MySQL;DB_CLOSE_DELAY=-1";
        try (var connection = DriverManager.getConnection(url, "sa", "");
                var statement = connection.createStatement()) {
            statement.execute("CREATE USER IF NOT EXISTS migrator PASSWORD 'migration-password' ADMIN");
        }
        registry.add("DB_URL", () -> url);
    }

    @Test
    void migrationUsesSeparateCredentialsOnApplicationDatabase() throws SQLException {
        try (var appConnection = dataSource.getConnection();
                var migrationConnection = flyway.getConfiguration().getDataSource().getConnection()) {
            assertThat(appConnection.getMetaData().getUserName()).isEqualTo("SA");
            assertThat(migrationConnection.getMetaData().getUserName()).isEqualTo("MIGRATOR");
            assertThat(migrationConnection.getMetaData().getURL())
                .isEqualTo(appConnection.getMetaData().getURL());
        }
        assertThat(new JdbcTemplate(dataSource).queryForObject(
            "SELECT COUNT(*) FROM flyway_account_test", Integer.class)).isZero();
    }
}
