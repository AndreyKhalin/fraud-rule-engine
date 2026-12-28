package io.github.AndreyKhalin;

import java.math.BigDecimal;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import redis.embedded.RedisServer;
import static org.junit.jupiter.api.Assertions.*;

class RedisIT {
    private Transaction tx(int second) {
        return new Transaction("test-" + second, "demo", BigDecimal.ONE, "BG",
                Instant.parse("2026-12-28T12:00:00.123456Z").plusSeconds(second));
    }

    @Test
    void compareAndRecover(@TempDir Path dir) throws Exception {
        int port;
        try (var socket = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            port = socket.getLocalPort();
        }
        var redis = RedisServer.newRedisServer().port(port).bind("127.0.0.1")
                .setting("dir " + dir).setting("save \"\"").build();
        try (var pg = DemoDatabase.start();
             var app = new SpringApplicationBuilder(Main.class).run(
                     "--spring.main.web-application-type=none","--spring.profiles.active=redis",
                     "--redis.port=" + port, "--redis.host=127.0.0.1",
                     "--spring.datasource.url=" + pg.getJdbcUrl("postgres","postgres"),
                     "--spring.datasource.username=postgres", "--spring.datasource.password=")) {
            var service = app.getBean(EvaluationService.class);
            var shadow = app.getBean(RedisWindow.class);
            redis.start();
            for (int time : new int[]{0,20,40,60,80,119,120}) service.evaluate(tx(time));
            service.evaluate(tx(120));
            assertEquals(7, shadow.matches.sum());
            shadow.compare(new EvaluationService.AttemptSaved(tx(120), 6));
            assertEquals(8, shadow.matches.sum());
            service.evaluate(tx(-1));
            assertEquals(1, shadow.mismatches.sum());
            redis.stop();
            assertEquals(50, service.evaluate(tx(121)).riskScore());
            assertEquals(1, shadow.failures.sum());
            redis.start();
            service.evaluate(tx(300));
            assertEquals(9, shadow.matches.sum());
        } finally {
            if (redis.isActive()) redis.stop();
        }
    }
}
