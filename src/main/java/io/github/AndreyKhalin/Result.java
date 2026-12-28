package io.github.AndreyKhalin;

import java.util.List;

public record Result(String transactionId, int riskScore, Decision decision, List<RuleResult> triggeredRules) {
    public enum Decision { ALLOW, REVIEW, BLOCK }

    public Result {
        triggeredRules = List.copyOf(triggeredRules);
    }
}
