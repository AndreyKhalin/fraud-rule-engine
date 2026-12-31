package io.github.AndreyKhalin;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.type.LogicalType;
import java.sql.Timestamp;
import java.util.Optional;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class EvaluationService {
    static class Conflict extends RuntimeException {}

    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final ObjectReader resultReader;
    private final Policy policy;
    private final Engine engine;
    private final ApplicationEventPublisher events;

    record AttemptSaved(Transaction tx, long windowCount) {}

    EvaluationService(JdbcTemplate db, ObjectMapper json, Policy policy, Engine engine, ApplicationEventPublisher events) {
        this.db = db;
        this.json = json;
        this.resultReader = storedResultReader(json);
        this.policy = policy;
        this.engine = engine;
        this.events = events;
    }

    private static ObjectReader storedResultReader(ObjectMapper json) {
        // A missing or malformed score must never silently become zero.
        var strict = json.copy();
        strict.coercionConfigFor(LogicalType.Integer)
                .setCoercion(CoercionInputShape.String, CoercionAction.Fail);
        strict.coercionConfigFor(LogicalType.Textual)
                .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail);
        return strict.readerFor(Result.class)
                .with(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                        DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
                        DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
                .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
    }

    private record Saved(Transaction input, Result result) {
        boolean matches(Transaction tx) {
            return input.getCardId().equals(tx.getCardId())
                    && input.getAmount().compareTo(tx.getAmount()) == 0
                    && input.getCountry().equals(tx.getCountry())
                    && input.getTimestamp().equals(tx.getTimestamp());
        }
    }

    private Optional<Saved> find(String id) {
        return db.query("SELECT * FROM attempts WHERE id = ?", (row, index) -> {
            var input = new Transaction(id, row.getString("card_id"), row.getBigDecimal("amount"),
                    row.getString("country"), row.getTimestamp("occurred_at").toInstant());
            return new Saved(input, readResult(id, row.getString("result")));
        }, id).stream().findFirst();
    }

    private Result readResult(String id, String stored) {
        try {
            Result result = resultReader.readValue(stored);
            if (result == null || !id.equals(result.transactionId())) {
                throw new ResultMappingException("Missing result or mismatched transaction ID");
            }
            return result;
        } catch (JsonProcessingException e) {
            throw new ResultMappingException("Unreadable saved result", e);
        }
    }

    Optional<Result> result(String id) {
        return find(id).map(Saved::result);
    }

    private void lock(int namespace, String key) {
        db.query("SELECT pg_advisory_xact_lock(?, hashtext(?))", rs -> { }, namespace, key);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Result evaluate(Transaction tx) {
        // Always acquire the operation lock before the card lock, in distinct namespaces.
        lock(1, tx.getId());
        var saved = find(tx.getId());
        if (saved.isPresent()) {
            if (!saved.get().matches(tx)) throw new Conflict();
            return saved.get().result();
        }

        lock(2, tx.getCardId());
        var time = tx.getTimestamp();
        long previous = db.queryForObject("""
                SELECT count(*) FROM attempts
                WHERE card_id = ? AND occurred_at > ? AND occurred_at <= ?
                """, Long.class, tx.getCardId(), Timestamp.from(time.minusSeconds(policy.seconds())),
                Timestamp.from(time));
        var result = engine.evaluate(tx, previous);
        try {
            db.update("""
                    INSERT INTO attempts (id, card_id, amount, country, occurred_at, result)
                    VALUES (?, ?, ?, ?, ?, ?::jsonb)
                    """, tx.getId(), tx.getCardId(), tx.getAmount(), tx.getCountry(),
                    Timestamp.from(time), json.writeValueAsString(result));
        } catch (JsonProcessingException e) {
            throw new ResultMappingException("Cannot serialize result", e);
        }
        events.publishEvent(new AttemptSaved(tx, previous + 1));
        return result;
    }
}
