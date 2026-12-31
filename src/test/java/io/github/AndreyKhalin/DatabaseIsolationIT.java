package io.github.AndreyKhalin;

import java.math.BigDecimal;
import java.time.Instant;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class DatabaseIsolationIT {
    @ParameterizedTest
    @ValueSource(strings = {"spring.datasource.url", "spring.flyway.url", "spring.datasource.hikari.jdbc-url"})
    void migrationsAndWritesStayInTheDemoDatabase(String override) throws Exception {
        try (var demo = DemoDatabase.start();
             var other = DemoDatabase.start();
             var app = DemoDatabase.application(demo).run(
                     "--spring.main.web-application-type=none",
                     "--spring.profiles.active=integration",
                     "--spring.datasource.username=postgres", "--spring.datasource.password=",
                     "--" + override + "=" + other.getJdbcUrl("postgres", "postgres"))) {
            var jdbc = app.getBean(JdbcTemplate.class);
            assertSame(jdbc.getDataSource(), app.getBean(Flyway.class).getConfiguration().getDataSource());
            assertEquals(demo.getPort(), jdbc.queryForObject("SELECT inet_server_port()", Integer.class));
            jdbc.execute("ALTER TABLE attempts ADD COLUMN isolation_probe boolean DEFAULT true");
            var tx = new Transaction("test-isolation", "demo-card", BigDecimal.ONE, "BG",
                    Instant.parse("2026-12-28T12:00:00Z"));
            app.getBean(EvaluationService.class).evaluate(tx);

            var expected = new JdbcTemplate(demo.getPostgresDatabase());
            var untouched = new JdbcTemplate(other.getPostgresDatabase());
            assertEquals(1, expected.queryForObject(
                    "SELECT count(*) FROM flyway_schema_history WHERE version = '1' AND success", Integer.class));
            assertEquals(1, expected.queryForObject(
                    "SELECT count(*) FROM attempts WHERE id = ? AND isolation_probe", Integer.class, tx.getId()));
            assertEquals(0, untouched.queryForObject(
                    "SELECT count(*) FROM pg_tables WHERE schemaname = 'public'", Integer.class));
        }
    }
}
