package io.github.AndreyKhalin;

public record RuleResult(String code, int points, String reason) {
    public RuleResult {
        if (code == null || code.isBlank() || reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("Rule result requires a code and a reason");
        }
        if (points < 1 || points > 100) {
            throw new IllegalArgumentException("Rule points must be between 1 and 100");
        }
    }
}
