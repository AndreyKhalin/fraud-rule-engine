package io.github.AndreyKhalin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.*;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.URI;
import java.net.http.*;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SentinelIT {
    private static final String API = "/api/v1/transactions/";
    private static final String DEMO_RESULT = """
            {"transactionId":"tx-demo-001","riskScore":40,"decision":"REVIEW",
             "triggeredRules":[{"code":"HIGH_AMOUNT","points":40,"reason":"Amount exceeds EUR limit"}]}
            """;
    private final HttpClient client = HttpClient.newHttpClient();
    private final ObjectMapper json = new ObjectMapper();
    private EmbeddedPostgres pg;
    private ServletWebServerApplicationContext app;
    private JdbcTemplate db;
    private String base;

    @BeforeAll
    void start() throws Exception {
        pg = DemoDatabase.start();
        boot();
    }

    private void boot() {
        app = (ServletWebServerApplicationContext) new SpringApplicationBuilder(Main.class).run(
                "--server.port=0", "--server.address=127.0.0.1",
                "--spring.datasource.url=" + pg.getJdbcUrl("postgres", "postgres"),
                "--spring.datasource.username=postgres", "--spring.datasource.password=",
                "--spring.profiles.active=integration");
        base = "http://127.0.0.1:" + app.getWebServer().getPort();
        db = app.getBean(JdbcTemplate.class);
    }

    @AfterAll
    void stop() throws Exception {
        if (app != null) app.close();
        if (pg != null) pg.close();
    }

    private String body(String id, String card, int second) {
        return """
            {"id":"%s","cardId":"%s","amount":10.00,"country":"BG","timestamp":"%s"}
            """.formatted(id, card, Instant.parse("2026-12-28T12:00:00Z").plusSeconds(second));
    }

    private String request(String path, String payload, int status) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create(base + path));
        if (payload != null) builder.header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload));
        var response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(status, response.statusCode(), response.body());
        if (status >= 400) {
            assertFalse(response.body().matches("(?is).*(exception|sql|trace|cardId|jdbc|postgres).*"));
        }
        return response.body();
    }

    private String post(String payload) throws Exception {
        return request(API + "evaluate", payload, 200);
    }

    private int count(String card) {
        return db.queryForObject("select count(*) from attempts where card_id=?", Integer.class, card);
    }

    private void seed(String card, int... times) throws Exception {
        int i = 0;
        for (int time : times) post(body(card + "-" + i++, card, time));
    }

    @Test
    void allDecisionsCountAndCap() throws Exception {
        for (int i = 0; i < 6; i++) {
            String payload = body("mix-" + i, "mixed", 0);
            if (i > 0) payload = payload.replace("BG", "ZZ");
            if (i > 1) payload = payload.replace("10.00", "10000.01");
            var result = json.readTree(post(payload));
            if (i == 5) {
                assertEquals(100, result.get("riskScore").asInt());
                assertEquals("BLOCK", result.get("decision").asText());
                assertEquals(3, result.get("triggeredRules").size());
            }
        }
    }

    @Test
    void windowAndLateEvents() throws Exception {
        seed("inside", 0,20,40,60,80);
        seed("edge", 0,20,40,60,80);
        seed("late", 0,20,40,60,80);
        assertEquals(50, json.readTree(post(body("six", "inside", 119))).get("riskScore").asInt());
        assertEquals(0, json.readTree(post(body("boundary", "edge", 120))).get("riskScore").asInt());
        assertEquals(0, json.readTree(post(body("older", "late", 79))).get("riskScore").asInt());
        assertEquals(0, json.readTree(request(API+"late-4/result", null, 200)).get("riskScore").asInt());
        assertEquals(0, json.readTree(post(body("alone", "other", 80))).get("riskScore").asInt());
    }

    private List<String> race(String first, String second) throws Exception {
        var gate = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> { gate.await(); return post(first); });
            var b = pool.submit(() -> { gate.await(); return post(second); });
            return List.of(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS));
        }
    }

    @Test
    void concurrentRequests() throws Exception {
        seed("race",0,0,0,0);
        var results = race(body("five","race",0), body("sixth","race",0));
        assertEquals(Set.of("ALLOW","REVIEW"), Set.of(
                json.readTree(results.getFirst()).get("decision").asText(),
                json.readTree(results.getLast()).get("decision").asText()));
        assertEquals(6, count("race"));
        var same = body("double","duplicate",0);
        var duplicates = race(same, same);
        assertEquals(duplicates.getFirst(), duplicates.getLast());
        assertEquals(1, count("duplicate"));
    }

    @Test
    void demoReplayAndRestart() throws Exception {
        String demo = body("tx-demo-001","card-demo-001",0).replace("10.00","10000.01");
        String saved = post(demo);
        assertEquals(json.readTree(DEMO_RESULT), json.readTree(saved));
        seed("card-demo-001",0,0,0,0,0);
        assertEquals(saved, post(demo));
        app.close();
        boot();
        assertEquals(saved, post(demo));
        request(API+"evaluate", demo.replace("10000.01","10000.02"),409);
        request(API+"evaluate", demo.replace("card-demo-001","different"),409);
        request(API+"evaluate", demo.replace("BG","ZZ"),409);
        request(API+"evaluate", demo.replace("12:00","12:01"),409);
        assertEquals(saved, request(API+"tx-demo-001/result",null,200));
        assertEquals(6, count("card-demo-001"));
        String scale = body("scale","scale",0);
        assertEquals(post(scale), post(scale.replace("10.00","10.0")));
    }

    @Test
    void invalidInputAndLimits() throws Exception {
        var valid = body("invalid","bad",0);
        for (var input : List.of("{", valid+"{}", valid.replace("BG","bg"), valid.replace("10.00","0"),
                valid.replace("10.00","10.00000000000000001"), valid.replace("10.00","1e-99"),
                valid.replace("10.00","null"), valid.replace("10.00","\"10\""), valid.replace("12:00","24:00"),
                valid.replace("{","{\"country\":\"ZZ\","), valid.replace("12-28","02-30"),
                valid.replace("10.00","0.001"), valid.replace("10.00","10000000000000000"),
                valid.replace("invalid","a".repeat(65)), valid.replace("bad","b".repeat(65)),
                valid.replace("00Z","00.0000001Z"), valid.replace("2026","1999"), valid.replace("2026","2100"),
                valid+" ".repeat(4097-valid.length()))) {
            request(API+"evaluate",input,400);
        }
        request(API+"invalid/result",null,404);
        assertEquals(0,count("bad"));
        var max = body("a".repeat(64),"b".repeat(64),0).replace("10.00","9999999999999999.99")
                .replace("2026-12-28T12:00:00Z","2099-12-31T23:59:59.999999Z");
        post(max+" ".repeat(4096-max.length()));
        post(body("m","n",0).replace("10.00","0.01").replace("2026-12-28T12:00:00Z","2000-01-01T00:00:00Z"));
    }

    @Test
    void databaseFailure() throws Exception {
        db.execute("alter table attempts add constraint fail_test check (id <> 'fail')");
        try {
            request(API+"evaluate",body("fail","rollback",0),503);
            assertEquals(0,count("rollback"));
        } finally {
            db.execute("alter table attempts drop constraint fail_test");
        }
        post(body("fail","rollback",0));
    }

    @Test
    @Order(Integer.MAX_VALUE)
    void databaseOffline() throws Exception {
        pg.close();
        pg = null;
        request(API+"evaluate",body("offline","offline",0),503);
        request(API+"offline/result",null,503);
    }

    @Test
    void documentation() throws Exception {
        var paths = json.readTree(request("/v3/api-docs", null, 200)).required("paths");
        var evaluate = paths.required(API + "evaluate").required("post");
        var postResponses = evaluate.required("responses");
        var getResponses = paths.required(API + "{id}/result").required("get").required("responses");
        assertFalse(postResponses.has("404"));
        assertFalse(getResponses.has("409"));

        var demo = evaluate.required("requestBody").at("/content/application~1json/example");
        assertEquals("tx-demo-001", demo.required("id").asText());
        for (var responses : List.of(postResponses, getResponses)) {
            assertEquals(json.readTree(DEMO_RESULT), responseExample(responses, "200"));
            assertEquals(json.readTree("{\"error\":\"Storage unavailable\"}"), responseExample(responses, "503"));
        }
        post(body("docs", "docs-card", 0));
        assertEquals(json.readTree(request(API + "evaluate", "{}", 400)), responseExample(postResponses, "400"));
        assertEquals(json.readTree(request(API + "bad.id/result", null, 400)), responseExample(getResponses, "400"));
        assertEquals(json.readTree(request(API + "missing/result", null, 404)), responseExample(getResponses, "404"));
        assertEquals(json.readTree(request(API + "evaluate", body("docs", "docs-card", 1), 409)),
                responseExample(postResponses, "409"));
        request("/swagger-ui/index.html",null,200);
    }

    private JsonNode responseExample(JsonNode responses, String status) {
        return responses.required(status).required("content").required("application/json").required("example");
    }
}
