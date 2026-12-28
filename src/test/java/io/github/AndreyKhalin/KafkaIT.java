package io.github.AndreyKhalin;

import java.net.URI;
import java.net.http.*;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.EmbeddedKafkaKraftBroker;
import static org.junit.jupiter.api.Assertions.*;

class KafkaIT {
    @Test
    void redeliveryAndHttpShareOneRow() throws Exception {
        String topic = "transactions.incoming";
        var broker = new EmbeddedKafkaKraftBroker(1, 1, topic);
        broker.brokerListProperty("test.sentinel.brokers");
        try (var pg = DemoDatabase.start()) {
            broker.afterPropertiesSet();
            try (var app = (ServletWebServerApplicationContext) new SpringApplicationBuilder(Main.class).run(
                    "--server.port=0", "--server.address=127.0.0.1", "--spring.profiles.active=kafka",
                    "--spring.kafka.bootstrap-servers=" + broker.getBrokersAsString(),
                    "--spring.datasource.url=" + pg.getJdbcUrl("postgres","postgres"),
                    "--spring.datasource.username=postgres", "--spring.datasource.password=");
                 var admin = Admin.create(Map.of("bootstrap.servers", broker.getBrokersAsString()))) {
                String event = """
                        {"id":"k1","cardId":"demo","amount":2,"country":"ZZ","timestamp":"2026-12-28T12:00:00Z"}
                        """;
                send(app, topic, event);
                send(app, topic, event);
                var partition = new TopicPartition(topic,0);
                long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
                long offset = 0;
                while (offset < 2 && System.nanoTime() < until) {
                    var offsets = admin.listConsumerGroupOffsets("sentinel")
                            .partitionsToOffsetAndMetadata().get(10, TimeUnit.SECONDS);
                    if (offsets.containsKey(partition)) offset = offsets.get(partition).offset();
                    if (offset < 2) Thread.sleep(100);
                }
                assertEquals(2, offset);
                var db = app.getBean(JdbcTemplate.class);
                assertEquals(1, db.queryForObject("select count(*) from attempts", Integer.class));
                String api = "http://127.0.0.1:" + app.getWebServer().getPort() + "/api/v1/transactions/";
                var client = HttpClient.newHttpClient();
                var get = HttpRequest.newBuilder(URI.create(api+"k1/result")).build();
                var post = HttpRequest.newBuilder(URI.create(api+"evaluate")).header("Content-Type","application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(event)).build();
                var saved = client.send(get, HttpResponse.BodyHandlers.ofString());
                assertEquals(200, saved.statusCode());
                assertEquals(saved.body(), client.send(post, HttpResponse.BodyHandlers.ofString()).body());
                assertEquals(1, db.queryForObject("select count(*) from attempts", Integer.class));
            }
        } finally {
            broker.destroy();
        }
    }

    @SuppressWarnings("unchecked")
    private void send(ServletWebServerApplicationContext app, String topic, String event) throws Exception {
        KafkaTemplate<String,String> producer = app.getBean(KafkaTemplate.class);
        producer.send(topic, event).get(10, TimeUnit.SECONDS);
    }
}
