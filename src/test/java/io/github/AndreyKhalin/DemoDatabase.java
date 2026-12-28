package io.github.AndreyKhalin;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;

final class DemoDatabase {
    static EmbeddedPostgres start() throws IOException {
        return EmbeddedPostgres.builder()
                .setServerConfig("listen_addresses", "127.0.0.1")
                .setServerConfig("log_error_verbosity", "terse")
                .setServerConfig("log_min_error_statement", "panic")
                .setServerConfig("log_parameter_max_length_on_error", "0")
                .start();
    }
}
