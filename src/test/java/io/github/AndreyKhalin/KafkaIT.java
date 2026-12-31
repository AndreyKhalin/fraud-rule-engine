package io.github.AndreyKhalin;

import com.zaxxer.hikari.HikariDataSource;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.net.URI;
import java.net.http.*;
import java.sql.Connection;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.RetryListener;
import org.springframework.kafka.test.EmbeddedKafkaKraftBroker;
import org.springframework.kafka.test.utils.KafkaTestUtils;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

class KafkaIT {
    private static final String TOPIC = "transactions.incoming";
    private static final TopicPartition DLT = new TopicPartition("transactions.incoming.DLT", 0);
    private static final String EVENT = """
            {"id":"k1","cardId":"demo","amount":2,"country":"ZZ","timestamp":"2026-12-28T12:00:00Z"}
            """;
    private final EmbeddedKafkaKraftBroker broker = new EmbeddedKafkaKraftBroker(1, 1, TOPIC);
    private EmbeddedPostgres pg;
    private ServletWebServerApplicationContext app;
    private Admin admin;
    private JdbcTemplate db;
    private KafkaTemplate<String, byte[]> producer;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void start() throws Exception {
        pg = DemoDatabase.start();
        broker.brokerListProperty("test.sentinel.brokers");
        broker.afterPropertiesSet();
        app = (ServletWebServerApplicationContext) DemoDatabase.application(pg).run(
                "--server.port=0", "--server.address=127.0.0.1", "--spring.profiles.active=kafka",
                "--spring.kafka.bootstrap-servers=" + broker.getBrokersAsString());
        admin = Admin.create(Map.of("bootstrap.servers", broker.getBrokersAsString()));
        db = app.getBean(JdbcTemplate.class);
        producer = app.getBean(KafkaTemplate.class);
    }

    @AfterEach
    void stop() throws Exception {
        try {
            if (admin != null) admin.close(Duration.ofSeconds(5));
            if (app != null) app.close();
        } finally {
            try {
                broker.destroy();
            } finally {
                if (pg != null) pg.close();
            }
        }
    }

    @Test
    void redeliveryAndHttpShareOneRow() throws Exception {
        send(EVENT);
        send(EVENT);
        awaitOffset(2);
        assertEquals(1, count());
        String api = "http://127.0.0.1:" + app.getWebServer().getPort() + "/api/v1/transactions/";
        try (var client = HttpClient.newHttpClient()) {
            var get = HttpRequest.newBuilder(URI.create(api + "k1/result")).build();
            var post = HttpRequest.newBuilder(URI.create(api + "evaluate")).header("Content-Type","application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(EVENT)).build();
            var saved = client.send(get, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, saved.statusCode());
            assertEquals(saved.body(), client.send(post, HttpResponse.BodyHandlers.ofString()).body());
            assertEquals(1, count());
        }
    }

    @Test
    void invalidInputAndConflictsDoNotRetryOrEnterTheDlt() throws Exception {
        var retries = new AtomicInteger();
        app.getBean(DefaultErrorHandler.class).setRetryListeners((record, error, attempt) -> retries.incrementAndGet());
        send(EVENT);
        send("{");
        send(EVENT.replace("\"amount\":2", "\"amount\":3"));
        send(EVENT.replace("k1", "k2"));
        awaitOffset(4);
        assertEquals(0, retries.get());
        assertEquals(0, dltSize());
        assertEquals(2, count());
        assertEquals(2, db.queryForObject("SELECT amount FROM attempts WHERE id = 'k1'", Integer.class));
    }

    @Test
    void corruptedDecisionIsParkedAndNextRecordIsProcessed() throws Exception {
        seedDamagedResult();
        var attempts = new AtomicInteger();
        app.getBean(DefaultErrorHandler.class).setRetryListeners((record, error, attempt) -> attempts.incrementAndGet());
        send(EVENT);
        send(EVENT.replace("k1", "k2"));
        awaitOffset(2);
        assertEquals(3, attempts.get());
        assertEquals(2, count());
        assertEquals("REVIEW", db.queryForObject(
                "SELECT result->>'decision' FROM attempts WHERE id = 'k2'", String.class));
        assertEquals("null", db.queryForObject("SELECT result::text FROM attempts WHERE id = 'k1'", String.class));
        assertEquals(1, dltSize());
        try (var reader = new KafkaConsumer<>(Map.of("bootstrap.servers", broker.getBrokersAsString(),
                "enable.auto.commit", false), new StringDeserializer(), new ByteArrayDeserializer())) {
            reader.assign(List.of(DLT));
            reader.seek(DLT, 0);
            var parked = KafkaTestUtils.getSingleRecord(reader, DLT.topic(), Duration.ofSeconds(10));
            assertEquals(TOPIC + ":0:0", parked.key());
            assertArrayEquals(EVENT.getBytes(UTF_8), parked.value());
            assertEquals(0, parked.headers().toArray().length);
        }
    }

    @Test
    void unavailableDatabaseRetriesSameOffsetUntilConnectionsReturn() throws Exception {
        send(EVENT);
        awaitOffset(1);
        var failures = new CountDownLatch(3);
        app.getBean(DefaultErrorHandler.class).setRetryListeners((record, error, attempt) -> {
            if (record.offset() == 1) failures.countDown();
        });
        var pool = app.getBean(HikariDataSource.class);
        var held = new ArrayList<Connection>();
        try {
            for (int i = 0; i < pool.getMaximumPoolSize(); i++) held.add(pool.getConnection());
            send(EVENT.replace("k1", "k2"));
            assertTrue(failures.await(35, SECONDS), "Expected three failed deliveries of offset 1");
            assertEquals(1, offset());
        } finally {
            for (var connection : held) connection.close();
        }
        awaitOffset(2);
        assertEquals(0, dltSize());
        assertEquals(2, count());
        assertEquals(1, db.queryForObject("SELECT count(*) FROM attempts WHERE id = 'k2'", Integer.class));
    }

    @Test
    void failedDltWriteKeepsTheSourceOffsetUntilRecovery() throws Exception {
        send(EVENT.replace("k1", "before"));
        awaitOffset(1);
        seedDamagedResult();
        var failed = new CountDownLatch(1);
        app.getBean(DefaultErrorHandler.class).setRetryListeners(new RetryListener() {
            @Override
            public void failedDelivery(ConsumerRecord<?, ?> record, Exception error, int attempt) {}

            @Override
            public void recoveryFailed(ConsumerRecord<?, ?> record, Exception original, Exception failure) {
                failed.countDown();
            }
        });
        // Only the DLT on this test's broker rejects the event.
        setDltLimit("64");
        send(EVENT);
        send(EVENT.replace("k1", "after"));
        assertTrue(failed.await(25, SECONDS), "Expected a rejected DLT publish");
        assertEquals(1, offset());
        assertEquals(0, dltSize());
        assertEquals(2, count());
        setDltLimit("1048576");
        awaitOffset(3);
        assertEquals(1, dltSize());
        assertEquals(3, count());
    }

    private void seedDamagedResult() {
        app.getBean(EvaluationService.class).evaluate(Input.parse(EVENT.getBytes(UTF_8)));
        assertEquals(1, db.update("UPDATE attempts SET result = 'null'::jsonb WHERE id = 'k1'"));
    }

    private void setDltLimit(String bytes) throws Exception {
        var topic = new ConfigResource(ConfigResource.Type.TOPIC, DLT.topic());
        var op = new AlterConfigOp(new ConfigEntry("max.message.bytes", bytes), AlterConfigOp.OpType.SET);
        admin.incrementalAlterConfigs(Map.of(topic, List.of(op))).all().get(10, SECONDS);
    }

    private int count() {
        return db.queryForObject("SELECT count(*) FROM attempts", Integer.class);
    }

    private void send(String event) throws Exception {
        var message = new ProducerRecord<>(TOPIC, "synthetic-key", event.getBytes(UTF_8));
        message.headers().add("untrusted", new byte[]{1});
        producer.send(message).get(10, SECONDS);
    }

    private long offset() throws Exception {
        var offsets = admin.listConsumerGroupOffsets("sentinel").partitionsToOffsetAndMetadata().get(10, SECONDS);
        var committed = offsets.get(new TopicPartition(TOPIC, 0));
        return committed == null ? 0 : committed.offset();
    }

    private long dltSize() throws Exception {
        return admin.listOffsets(Map.of(DLT, OffsetSpec.latest())).all().get(10, SECONDS).get(DLT).offset();
    }

    private void awaitOffset(long expected) throws Exception {
        long until = System.nanoTime() + SECONDS.toNanos(30);
        while (offset() < expected && System.nanoTime() < until) Thread.sleep(100);
        assertEquals(expected, offset());
    }
}
