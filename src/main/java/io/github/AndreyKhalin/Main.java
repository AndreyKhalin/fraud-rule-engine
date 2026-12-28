package io.github.AndreyKhalin;

import java.math.BigDecimal;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class Main {
    public static void main(String[] args) {
        SpringApplication.run(Main.class, args);
    }

    @Bean
    Policy policy(@Value("${rules.limit}") BigDecimal limit, @Value("${rules.countries}") Set<String> countries,
                  @Value("${rules.attempts}") int attempts, @Value("${rules.seconds}") int seconds,
                  @Value("${rules.amount-points}") int amount, @Value("${rules.country-points}") int country,
                  @Value("${rules.velocity-points}") int velocity, @Value("${rules.review}") int review,
                  @Value("${rules.block}") int block) {
        return new Policy(limit, countries, attempts, seconds, amount, country, velocity, review, block);
    }

    @Bean
    Engine engine(Policy policy) {
        return policy.engine();
    }
}
