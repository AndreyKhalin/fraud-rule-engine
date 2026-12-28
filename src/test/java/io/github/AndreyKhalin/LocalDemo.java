package io.github.AndreyKhalin;

import org.springframework.boot.SpringApplication;

/** Disposable database for the local walkthrough only. */
public class LocalDemo {
    public static void main(String[] args) throws Exception {
        var pg = DemoDatabase.start();
        try (pg; var app = SpringApplication.run(Main.class,
                "--server.address=127.0.0.1", "--spring.profiles.active=demo",
                "--spring.datasource.url=" + pg.getJdbcUrl("postgres","postgres"),
                "--spring.datasource.username=postgres", "--spring.datasource.password=")) {
            System.out.println("Temporary Sentinel demo ready. Press Enter to stop.");
            System.in.read();
        }
    }
}
