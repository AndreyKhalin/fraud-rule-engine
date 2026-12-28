package io.github.AndreyKhalin;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class EngineTest {
    private final Policy policy = new Policy(new BigDecimal("10000"), Set.of("ZZ"), 5, 120, 40, 40, 50, 40, 80);

    @ParameterizedTest
    @CsvSource({
        "120.50,BG,0,0,ALLOW,''",
        "10000.00,BG,0,0,ALLOW,''",
        "10000.01,BG,0,40,REVIEW,HIGH_AMOUNT",
        "10000.01,ZZ,0,80,BLOCK,HIGH_AMOUNT DEMO_COUNTRY",
        "10.00,BG,5,50,REVIEW,VELOCITY",
        "10000.01,ZZ,5,100,BLOCK,HIGH_AMOUNT DEMO_COUNTRY VELOCITY"
    })
    void acceptance(BigDecimal amount, String country, long previous, int score, String decision, String codes) {
        var tx = new Transaction("test", "card", amount, country, Instant.EPOCH);
        var result = policy.engine().evaluate(tx, previous);
        assertEquals(score, result.riskScore());
        assertEquals(decision, result.decision().name());
        assertEquals(codes, String.join(" ", result.triggeredRules().stream().map(RuleResult::code).toList()));
        if (score == 100) {
            assertEquals(130, result.triggeredRules().stream().mapToInt(RuleResult::points).sum());
        }
    }

    @ParameterizedTest
    @CsvSource({"39,ALLOW","40,REVIEW","79,REVIEW","80,BLOCK"})
    void injectedRule(int points, String decision) {
        FraudRule custom = (tx, previous) -> java.util.Optional.of(new RuleResult("TEST", points, "Example"));
        var engine = new Engine(List.of(custom), 40, 80);
        var tx = new Transaction("test", "card", BigDecimal.ONE, "BG", Instant.EPOCH);
        assertEquals(decision, engine.evaluate(tx, 0).decision().name());
    }

    @Test
    void rejectsInvalidSettings() {
        assertThrows(IllegalArgumentException.class,
                () -> new Policy(BigDecimal.ONE, Set.of("ZZ"), 5, 0, 40, 40, 50, 40, 80));
    }
}
