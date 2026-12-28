package io.github.AndreyKhalin;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Profile;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.stereotype.Component;
import org.springframework.util.backoff.FixedBackOff;

@Component
@Profile("kafka")
class Incoming {
    private final EvaluationService service;

    Incoming(EvaluationService service) {
        this.service = service;
    }

    @KafkaListener(topics = "transactions.incoming")
    void consume(byte[] payload) {
        service.evaluate(Input.parse(payload));
    }

    @Bean
    static DefaultErrorHandler retryHandler() {
        var handler = new DefaultErrorHandler((record, error) ->
                System.err.println("Rejected invalid or conflicting demo event"),
                new FixedBackOff(1000, FixedBackOff.UNLIMITED_ATTEMPTS));
        handler.addNotRetryableExceptions(Input.Invalid.class, EvaluationService.Conflict.class);
        return handler;
    }
}
