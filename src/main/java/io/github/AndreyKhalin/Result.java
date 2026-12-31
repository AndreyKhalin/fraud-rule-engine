package io.github.AndreyKhalin;

import java.util.List;

public record Result(String transactionId, int riskScore, Decision decision, List<RuleResult> triggeredRules) {
    private static final int MAX_SCORE = 100;

    public enum Decision { ALLOW, REVIEW, BLOCK }

    public Result {
        if (transactionId == null || transactionId.isBlank()) {
            throw new IllegalArgumentException("Result requires a transaction ID");
        }
        if (decision == null || triggeredRules == null) {
            throw new IllegalArgumentException("Result requires a decision and a list of triggered rules");
        }
        if (riskScore < 0 || riskScore > MAX_SCORE) {
            throw new IllegalArgumentException("Risk score must be between 0 and 100");
        }
        // Every policy uses integer thresholds 1 <= review < block <= MAX_SCORE.
        // Keep historical decisions unless no such pair of thresholds could produce them.
        boolean possible = switch (decision) {
            case ALLOW -> riskScore <= MAX_SCORE - 2;
            case REVIEW -> riskScore >= 1 && riskScore < MAX_SCORE;
            case BLOCK -> riskScore >= 2;
        };
        if (!possible) {
            throw new IllegalArgumentException("Decision is incompatible with the risk score");
        }
        triggeredRules = List.copyOf(triggeredRules);
        if (riskScore != scoreFor(triggeredRules)) {
            throw new IllegalArgumentException("Risk score does not match the recorded rule contributions");
        }
    }

    static int scoreFor(List<RuleResult> rules) {
        return (int) Math.min(MAX_SCORE, rules.stream().mapToLong(RuleResult::points).sum());
    }
}
