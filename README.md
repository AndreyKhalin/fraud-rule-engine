# Sentinel

Local synthetic EUR fraud scoring demo. No payment processing. Use fake tokens only.

## Fastest start

Linux x86-64, non-root user, JDK 25, Maven 3.9+, POSIX shell and an executable temporary directory. Maven downloads native test binaries on first use.

```sh
sh scripts/demo.sh
```

Wait for “Temporary Sentinel demo ready”. Press Enter to stop. Each invocation gets a **fresh** PostgreSQL database on loopback with local trust authentication. Use only on a trusted single-user machine. For persistence use Compose or your own dedicated demo database.

In another terminal, run twice, then read the result:

```sh
api=http://127.0.0.1:8080/api/v1/transactions
curl -i "$api/evaluate" -H 'Content-Type: application/json' -d '{
  "id":"tx-demo-001","cardId":"card-demo-001","amount":10000.01,
  "country":"BG","timestamp":"2026-12-28T12:00:00Z"
}'
curl -i "$api/tx-demo-001/result"
```

Both endpoints return 200 on a fresh demo:

```json
{"transactionId":"tx-demo-001","riskScore":40,"decision":"REVIEW","triggeredRules":[{"code":"HIGH_AMOUNT","points":40,"reason":"Amount exceeds EUR limit"}]}
```

[Swagger UI](http://127.0.0.1:8080/swagger-ui/index.html) · [OpenAPI](http://127.0.0.1:8080/v3/api-docs)

## Persistent demo

Docker with Compose v2. Create a private password once per volume, keep it across restarts. The following creates a local ignored file only if absent.

```sh
(umask 077; set -C; echo "DB_PASSWORD=$(openssl rand -hex 24)" > .env)
docker compose up --build
# Later, stop without deleting data
docker compose down
```

Only loopback port 8080 is published. PostgreSQL 17 stays on the project network. For a separate demonstration use a fresh Compose project name with `-p`. Alternatively export DB_PASSWORD for a dedicated local PostgreSQL database (DB_USER defaults to sentinel, DB_URL to jdbc:postgresql://127.0.0.1:5432/sentinel) and run `mvn spring-boot:run`. Flyway creates the schema automatically. Never point it at a shared production DB. Configure external DB error logging as in compose.yaml.

## Contract

- JSON object with exactly the five fields above, up to 4096 bytes. IDs are 1–64 ASCII letters, digits, hyphens or underscores. Country matches [A-Z]{2}, including fictional codes. EUR amounts are JSON numbers from 0.01 to 9999999999999999.99, exact cents only. UTC timestamps use YYYY-MM-DDTHH:mm:ss[.ffffff]Z, years 2000–2099, up to six fractional digits.
- Invalid input 400, missing result 404, changed input for an existing ID 409, storage failure 503. All decisions including BLOCK return 200. Repeat IDs return the original decision even after policy changes. 10.0 and 10.00 compare equal.
- Educational defaults in [application.properties](src/main/resources/application.properties), overridable at startup, e.g. RULES_LIMIT=5000. HIGH_AMOUNT above 10000 adds 40, DEMO_COUNTRY in ZZ adds 40, VELOCITY above five attempts including this one adds 50. Cap 100. ALLOW below 40, REVIEW from 40, BLOCK from 80.
- Only committed attempts on this card in (t−120s,t] plus the current one count. Late arrivals exclude future events and never revise earlier results. Simultaneous events are serialized in lock order. No currency conversion, history retention job, authentication or public exposure.

## Verify

```sh
mvn test
mvn verify
```

Surefire runs unit tests. Failsafe runs SentinelIT (HTTP, restart, concurrency, rollback and outage), KafkaIT and RedisIT with isolated native PostgreSQL, JVM Kafka and native Redis. No Docker required. Inspect target/surefire-reports and target/failsafe-reports. CI verifies without deploying.

## Optional profiles

Spring profiles kafka and redis work independently. For local services set SPRING_PROFILES_ACTIVE=kafka,redis and optionally KAFKA_BROKERS (default 127.0.0.1:9092), REDIS_HOST / REDIS_PORT (127.0.0.1:6379). For Compose use:

```sh
docker compose -f compose.yaml -f compose.extras.yaml up --build
# From another terminal
sh scripts/generate.sh | docker compose -f compose.yaml -f compose.extras.yaml exec -T kafka /opt/kafka/bin/kafka-console-producer.sh --bootstrap-server kafka:9092 --topic transactions.incoming
curl -i http://127.0.0.1:8080/api/v1/transactions/gen-6/result
```

Allow time for consumption. Expect REVIEW, 50 on a fresh database. Re-running the generator replays the same six IDs. Valid records commit offsets after database commit. Invalid/conflicting events are discarded with a generic warning. Storage errors retry and may stall a partition. No dead letter queue. Redis compares a post-commit sorted set against PostgreSQL. Loss, expiry, out-of-order delivery and downtime can cause mismatches. No automatic backfill. Neither service is required for basic scoring. Both profiles have isolated integration tests. Compose and hosted CI still require environment verification.

See [walkthrough](docs/walkthrough.md) and [design decisions](docs/decisions.md) in Russian.
