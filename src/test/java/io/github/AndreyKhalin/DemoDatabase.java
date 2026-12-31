package io.github.AndreyKhalin;

import com.zaxxer.hikari.HikariDataSource;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.util.Map;
import org.springframework.boot.autoconfigure.flyway.FlywayDataSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Bean;

final class DemoDatabase {
    static SpringApplicationBuilder application(EmbeddedPostgres pg) {
        return new SpringApplicationBuilder(Main.class, DemoDatabase.class)
                .initializers(context -> context.getBeanFactory().registerSingleton("temporaryPostgres", pg));
    }

    // Only the test launcher registers this bean. No external JDBC properties are bound to the pool.
    @Bean
    @FlywayDataSource
    HikariDataSource dataSource(EmbeddedPostgres pg) {
        var pool = new HikariDataSource();
        pool.setDataSource(pg.getPostgresDatabase(Map.of(
                "connectTimeout", "3", "socketTimeout", "10", "logServerErrorDetail", "false")));
        pool.setConnectionTimeout(3000);
        return pool;
    }

    static EmbeddedPostgres start() throws IOException {
        return EmbeddedPostgres.builder()
                .setServerConfig("listen_addresses", "127.0.0.1")
                .setServerConfig("unix_socket_directories", "")
                .setServerConfig("log_error_verbosity", "terse")
                .setServerConfig("log_min_error_statement", "panic")
                .setServerConfig("log_parameter_max_length_on_error", "0")
                .start();
    }
}
