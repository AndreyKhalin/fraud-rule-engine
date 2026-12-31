package io.github.AndreyKhalin;

/** Disposable database for the local walkthrough only. */
public class LocalDemo {
    public static void main(String[] args) throws Exception {
        var pg = DemoDatabase.start();
        try (pg; var app = DemoDatabase.application(pg).run(
                "--server.address=127.0.0.1", "--spring.profiles.active=demo")) {
            System.out.println("Temporary Sentinel demo ready. Press Enter to stop.");
            System.in.read();
        }
    }
}
