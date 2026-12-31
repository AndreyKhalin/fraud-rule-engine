package io.github.AndreyKhalin;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.PayloadApplicationEvent;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResultMappingIT {
    private static final String REQUEST = """
            {"id":"mapping-test","cardId":"demo","amount":10,"country":"BG","timestamp":"2026-12-28T12:00:00Z"}
            """;

    @Test
    void resultSerializationFailureReturnsInternalErrorBeforeInsert() throws Exception {
        var attempted = new AtomicBoolean();
        assertInternalError(app -> {
            var module = new SimpleModule().addSerializer(Result.class, new JsonSerializer<Result>() {
                @Override
                public void serialize(Result result, JsonGenerator generator, SerializerProvider provider)
                        throws JsonMappingException {
                    attempted.set(true);
                    throw JsonMappingException.from(generator, "Private serialization details");
                }
            });
            app.getBean(ObjectMapper.class).registerModule(module);
        });
        assertTrue(attempted.get(), "Expected an attempt to serialize Result");
    }

    @Test
    void unexpectedListenerFailureRollsBackInsert() throws Exception {
        var rowVisibleBeforeFailure = new AtomicBoolean();
        assertInternalError(app -> app.addApplicationListener(event -> {
            if (event instanceof PayloadApplicationEvent<?> payload
                    && payload.getPayload() instanceof EvaluationService.AttemptSaved) {
                rowVisibleBeforeFailure.set(countAttempts(app) == 1);
                throw new IllegalStateException("Private listener details");
            }
        }));
        assertTrue(rowVisibleBeforeFailure.get(), "The listener must run after INSERT and before commit");
    }

    private void assertInternalError(Consumer<ServletWebServerApplicationContext> injectFailure) throws Exception {
        try (var pg = DemoDatabase.start();
             var app = (ServletWebServerApplicationContext) DemoDatabase.application(pg).run(
                     "--server.port=0", "--server.address=127.0.0.1", "--spring.profiles.active=integration");
             var client = HttpClient.newHttpClient()) {
            injectFailure.accept(app);
            var endpoint = URI.create("http://127.0.0.1:" + app.getWebServer().getPort()
                    + "/api/v1/transactions/evaluate");
            var request = HttpRequest.newBuilder(endpoint)
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(REQUEST))
                    .build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(500, response.statusCode());
            assertEquals("{\"error\":\"Internal server error\"}", response.body());
            assertEquals(0, countAttempts(app));
        }
    }

    private int countAttempts(ServletWebServerApplicationContext app) {
        return app.getBean(JdbcTemplate.class).queryForObject("SELECT count(*) FROM attempts", Integer.class);
    }
}
