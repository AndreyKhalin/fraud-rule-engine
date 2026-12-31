package io.github.AndreyKhalin;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.stereotype.Component;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.util.backoff.FixedBackOff;

@Component
@Profile("kafka")
class Incoming {
    private static final Logger log = LoggerFactory.getLogger(Incoming.class);
    private static final String DEAD_LETTER_TOPIC = "transactions.incoming.DLT";
    private final EvaluationService service;

    Incoming(EvaluationService service) {
        this.service = service;
    }

    @KafkaListener(topics = "transactions.incoming")
    void consume(ConsumerRecord<byte[], byte[]> record) {
        try {
            service.evaluate(Input.parse(record.value()));
        } catch (Input.Invalid | EvaluationService.Conflict rejected) {
            log.warn("Rejected {} at {}", rejected.getClass().getSimpleName(), source(record));
        }
    }

    @Bean
    static NewTopic deadLetterTopic() {
        return TopicBuilder.name(DEAD_LETTER_TOPIC).partitions(1).replicas(1).build();
    }

    @Bean
    static DefaultErrorHandler retryHandler(KafkaTemplate<Object, Object> producer) {
        var handler = new DefaultErrorHandler((record, error) -> park(producer, record),
                new FixedBackOff(1000, 2));
        var storage = new ExponentialBackOffWithMaxRetries(5);
        storage.setInitialInterval(1000);
        storage.setMultiplier(2);
        storage.setMaxInterval(15000);
        handler.setBackOffFunction((record, error) ->
                error instanceof CannotCreateTransactionException
                || error instanceof DataAccessResourceFailureException
                || error instanceof TransientDataAccessException ? storage : null);
        // Alternating exceptions on the same record must not restart its retry budget.
        handler.setResetStateOnExceptionChange(false);
        handler.setLogLevel(KafkaException.Level.DEBUG);
        handler.setRetryListeners((record, error, attempt) ->
                log.warn("Processing failed at {}, attempt {}", source(record), attempt));
        return handler;
    }

    private static String source(ConsumerRecord<?, ?> record) {
        return record.topic() + ":" + record.partition() + ":" + record.offset();
    }

    private static void park(KafkaTemplate<Object, Object> producer, ConsumerRecord<?, ?> record) {
        // Do not copy untrusted headers, the original key or exception details to the DLT.
        // Returning normally allows the container to commit the source offset.
        String key = source(record);
        try {
            producer.send(DEAD_LETTER_TOPIC, key, record.value()).get(15, TimeUnit.SECONDS);
            log.warn("Sent {} to {}", key, DEAD_LETTER_TOPIC);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("DLT publish interrupted", interrupted);
        } catch (ExecutionException | TimeoutException failure) {
            throw new IllegalStateException("DLT publish not confirmed", failure);
        }
    }
}
