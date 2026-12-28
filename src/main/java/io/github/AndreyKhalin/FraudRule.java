package io.github.AndreyKhalin;

import java.util.Optional;

@FunctionalInterface
interface FraudRule {
    Optional<RuleResult> evaluate(Transaction transaction, long previousAttempts);
}
