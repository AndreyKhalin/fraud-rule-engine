package io.github.AndreyKhalin;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;

record Policy(BigDecimal limit, Set<String> countries, int attempts, int seconds,
              int amountPoints, int countryPoints, int velocityPoints, int review, int block) {
    Policy {
        countries = Set.copyOf(countries);
        if (limit.signum() <= 0 || limit.stripTrailingZeros().scale() > 2
                || countries.isEmpty() || countries.stream().anyMatch(c -> !c.matches("[A-Z]{2}"))
                || attempts < 1 || seconds < 1 || seconds > 86400
                || IntStream.of(amountPoints, countryPoints, velocityPoints).anyMatch(p -> p < 1 || p > 100)) {
            throw new IllegalArgumentException("Invalid demo rule settings");
        }
    }

    Engine engine() {
        return new Engine(List.of(
                (tx, previous) -> hit(tx.getAmount().compareTo(limit) > 0,
                        "HIGH_AMOUNT", amountPoints, "Amount exceeds EUR limit"),
                (tx, previous) -> hit(countries.contains(tx.getCountry()),
                        "DEMO_COUNTRY", countryPoints, "Country in demo set"),
                (tx, previous) -> hit(previous >= attempts,
                        "VELOCITY", velocityPoints, "Too many attempts in window")
        ), review, block);
    }

    private static Optional<RuleResult> hit(boolean matches, String code, int points, String reason) {
        return matches ? Optional.of(new RuleResult(code, points, reason)) : Optional.empty();
    }
}
