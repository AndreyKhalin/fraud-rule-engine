package io.github.AndreyKhalin;

import java.util.List;
import java.util.concurrent.atomic.LongAdder;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import redis.clients.jedis.Jedis;

@Component
@Profile("redis")
class RedisWindow {
    // All dynamic data are arguments. The newest event determines retention even on late delivery.
    private static final String UPDATE = """
            local key = KEYS[1]
            local t = tonumber(ARGV[1])
            local width = tonumber(ARGV[2]) * 1000000
            local tail = redis.call('ZREVRANGE', key, 0, 0, 'WITHSCORES')
            local newest = math.max(t, tonumber(tail[2]) or t)
            if t <= newest - width then return -1 end
            redis.call('ZADD', key, 'NX', ARGV[1], ARGV[3])
            redis.call('ZREMRANGEBYSCORE', key, '-inf', string.format('%.0f',newest-width))
            redis.call('EXPIRE', key, ARGV[2])
            return redis.call('ZCOUNT', key, '('..string.format('%.0f',t-width), ARGV[1])
            """;

    private final String host;
    private final int port;
    private final Policy policy;
    final LongAdder matches = new LongAdder();
    final LongAdder mismatches = new LongAdder();
    final LongAdder failures = new LongAdder();

    RedisWindow(@Value("${redis.host:127.0.0.1}") String host, @Value("${redis.port:6379}") int port,
                Policy policy) {
        this.host = host;
        this.port = port;
        this.policy = policy;
    }

    @TransactionalEventListener
    void compare(EvaluationService.AttemptSaved event) {
        Transaction tx = event.tx();
        var time = tx.getTimestamp();
        long micros = time.getEpochSecond() * 1_000_000 + time.getNano() / 1000;
        try (var redis = new Jedis(host, port, 300)) {
            long count = (Long) redis.eval(UPDATE, List.of("sentinel:" + tx.getCardId()),
                    List.of(Long.toString(micros), Integer.toString(policy.seconds()), tx.getId()));
            if (count == event.windowCount()) {
                matches.increment();
            } else {
                mismatches.increment();
                LoggerFactory.getLogger(getClass()).warn("Shadow window differs from PostgreSQL");
            }
        } catch (RuntimeException unavailable) {
            failures.increment();
            LoggerFactory.getLogger(getClass()).warn("Shadow window unavailable");
        }
    }
}
