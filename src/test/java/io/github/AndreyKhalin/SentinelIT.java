package io.github.AndreyKhalin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.*;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SentinelIT {
    private static final String API = "/api/v1/transactions/";
    private static final String INTERNAL_ERROR = "{\"error\":\"Internal server error\"}";
    private static final String UNAVAILABLE = "{\"error\":\"Storage unavailable\"}";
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
        app = (ServletWebServerApplicationContext) DemoDatabase.application(pg).run(
                "--server.port=0", "--server.address=127.0.0.1",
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
        return request(path, payload, status, null);
    }

    private String request(String path, String payload, int status, String accept) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create(base + path));
        if (accept != null) builder.header("Accept", accept);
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
    void unsupportedAcceptDoesNotPersistOrAffectVelocity() throws Exception {
        for (int i = 0; i < 5; i++) {
            request(API + "evaluate", body("rejected-" + i, "format", 0), 406, "text/plain");
        }
        assertEquals(0, count("format"));
        request(API + "rejected-0/result", null, 404);
        var accepted = json.readTree(request(API + "evaluate", body("accepted", "format", 0),
                200, "application/json"));
        assertEquals("ALLOW", accepted.required("decision").asText());
        assertEquals(0, accepted.required("riskScore").asInt());
        assertTrue(accepted.required("triggeredRules").isEmpty());
        assertEquals(1, count("format"));
        request(API + "accepted/result", null, 406, "text/plain");
    }

    @Test
    void corruptedResultReturns500OnReadAndReplay() throws Exception {
        String payload = body("corrupt", "corrupt-card", 0);
        var saved = json.readValue(post(payload), ObjectNode.class);
        var service = app.getBean(EvaluationService.class);
        var withRule = saved.deepCopy().put("riskScore", 40);
        var rule = json.createObjectNode().put("code", "HISTORICAL").put("points", 40).put("reason", "Demo");
        var damaged = List.<JsonNode>of(
                json.nullNode(), json.createArrayNode(), json.readTree("{\"triggeredRules\":[]}"),
                saved.deepCopy().put("transactionId", "another-id"),
                saved.deepCopy().put("transactionId", " "),
                saved.deepCopy().without("riskScore"),
                saved.deepCopy().putNull("riskScore"),
                saved.deepCopy().put("riskScore", -1),
                saved.deepCopy().put("riskScore", 101),
                saved.deepCopy().put("riskScore", 0.5),
                saved.deepCopy().put("riskScore", "0"),
                saved.deepCopy().put("riskScore", 40),
                saved.deepCopy().put("decision", "REVIEW"), // score 0
                saved.deepCopy().put("decision", "BLOCK"),  // score 0
                singleRuleResult(saved, rule, 1, "BLOCK"),
                singleRuleResult(saved, rule, 99, "ALLOW"),
                singleRuleResult(saved, rule, 100, "ALLOW"),
                singleRuleResult(saved, rule, 100, "REVIEW"),
                saved.deepCopy().putNull("decision"),
                saved.deepCopy().put("decision", 0),
                saved.deepCopy().putNull("triggeredRules"),
                saved.deepCopy().set("triggeredRules", json.createArrayNode().addNull()),
                withRule.deepCopy().set("triggeredRules", json.createArrayNode().add(rule.deepCopy().put("code", 1))),
                withRule.deepCopy().set("triggeredRules", json.createArrayNode().add(rule.deepCopy().put("reason", ""))));
        for (var entry : damaged) {
            String invalid = entry.toString();
            assertEquals(1, db.update("UPDATE attempts SET result = ?::jsonb WHERE id = ?", invalid, "corrupt"));
            assertThrows(ResultMappingException.class, () -> service.result("corrupt"), invalid);
            assertEquals(INTERNAL_ERROR, request(API + "corrupt/result", null, 500));
            assertEquals(INTERNAL_ERROR, request(API + "evaluate", payload, 500));
        }
        assertEquals(1, count("corrupt-card"));
    }

    private static ObjectNode singleRuleResult(ObjectNode saved, ObjectNode rule, int points, String decision) {
        var entry = saved.deepCopy().put("riskScore", points).put("decision", decision);
        entry.putArray("triggeredRules").add(rule.deepCopy().put("points", points));
        return entry;
    }

    @Test
    void changedPolicyDoesNotReclassifyStoredDecision() throws Exception {
        String payload = body("policy", "policy-card", 0).replace("10.00", "10000.01");
        var original = json.readValue(post(payload), Result.class);
        assertEquals(Result.Decision.REVIEW, original.decision());
        try (var changed = DemoDatabase.application(pg).run("--spring.main.web-application-type=none",
                "--spring.profiles.active=integration", "--rules.review=60")) {
            var service = changed.getBean(EvaluationService.class);
            var tx = Input.parse(payload.getBytes(StandardCharsets.UTF_8));
            assertEquals(Result.Decision.ALLOW, changed.getBean(Engine.class).evaluate(tx, 0).decision());
            assertEquals(original, service.result(tx.getId()).orElseThrow());
            assertEquals(original, service.evaluate(tx));
            assertEquals(1, count("policy-card"));
        }
    }

    @Test
    void databaseFailure() throws Exception {
        db.execute("alter table attempts add constraint fail_test check (id <> 'fail')");
        try {
            assertEquals(INTERNAL_ERROR, request(API + "evaluate", body("fail", "rollback", 0), 500));
            assertEquals(0, count("rollback"));
        } finally {
            db.execute("alter table attempts drop constraint fail_test");
        }
        post(body("fail", "rollback", 0));
        assertEquals(1, count("rollback"));
    }

    @Test
    @Order(Integer.MAX_VALUE)
    void databaseOffline() throws Exception {
        pg.close();
        pg = null;
        assertEquals(UNAVAILABLE, request(API + "evaluate", body("offline", "offline", 0), 503));
        assertEquals(UNAVAILABLE, request(API + "offline/result", null, 503));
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
            assertTrue(responses.required("406").required("description").asText().contains("application/json"));
            assertEquals(json.readTree(INTERNAL_ERROR), responseExample(responses, "500"));
            assertEquals(json.readTree(UNAVAILABLE), responseExample(responses, "503"));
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
