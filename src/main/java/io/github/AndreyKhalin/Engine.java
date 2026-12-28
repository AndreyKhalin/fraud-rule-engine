package io.github.AndreyKhalin;

import java.util.ArrayList;
import java.util.List;
import static io.github.AndreyKhalin.Result.Decision.*;

record Engine(List<FraudRule> rules, int review, int block) {
    Engine {
        rules = List.copyOf(rules);
        if (review < 1 || block <= review || block > 100) {
            throw new IllegalArgumentException("Expected 0 < review < block <= 100");
        }
    }

    Result evaluate(Transaction tx, long previousAttempts) {
        var hits = new ArrayList<RuleResult>();
        for (var rule : rules) {
            rule.evaluate(tx, previousAttempts).ifPresent(hits::add);
        }
        int score = Math.min(100, hits.stream().mapToInt(RuleResult::points).sum());
        var decision = score >= block ? BLOCK : score >= review ? REVIEW : ALLOW;
        return new Result(tx.getId(), score, decision, hits);
    }
}
