# Sentinel

[![Verify](https://github.com/AndreyKhalin/fraud-rule-engine/actions/workflows/verify.yml/badge.svg?branch=main)](https://github.com/AndreyKhalin/fraud-rule-engine/actions/workflows/verify.yml)

Sentinel scores synthetic EUR transactions with Java 25 and Spring Boot. Each decision includes a score and the rules that triggered it. It runs locally on fake card tokens and never moves money.

| Example with the default rules | Score | Decision |
|---|---:|---|
| First attempt for €10,000.00 in BG | 0 | `ALLOW` |
| First attempt for €10,000.01 in BG | 40 | `REVIEW` |
| First attempt for €10,000.01 in the demo country ZZ | 80 | `BLOCK` |
| Sixth distinct €10 attempt on one card in 120 seconds in BG | 50 | `REVIEW` |

## How a decision is made

```mermaid
flowchart LR
    HTTP[REST API] --> Input
    Kafka[Optional Kafka consumer] --> Input
    Input --> Service[EvaluationService]
    Service -->|Score a new attempt| Engine[Java rules]
    Engine -->|Score and reasons| Service
    Service <-->|History and decisions| DB[(PostgreSQL)]
    Service -.->|Compare counts after commit| Redis[(Optional Redis)]
```

The service uses the same transaction ID for REST and Kafka. Replaying a transaction through either entry point reuses the saved decision. For new IDs, a per-card lock keeps two concurrent requests from both counting themselves as the fifth attempt.

## Run locally

Choose one setup at a time. Both use port 8080. For the six-event Kafka demo, see [Optional profiles](#optional-profiles).

### Temporary PostgreSQL

Use Linux x86-64, a non-root account, JDK 25, Maven 3.9+, a POSIX shell and an executable temporary directory. Maven downloads native test binaries on first use.

```sh
sh scripts/demo.sh
```

Wait for “Temporary Sentinel demo ready”. Press Enter to stop. Each invocation gets a **fresh** PostgreSQL database on loopback with local trust authentication. Use only on a trusted single-user machine. This launcher selects the `demo` profile.

### Persistent PostgreSQL with Docker Compose

Run from the repository root with Docker Compose and OpenSSL. Keep the same password for the lifetime of the database volume. The first command creates a private, ignored `.env` only if absent.

```sh
if [ ! -e .env ]; then
  (umask 077; set -C; password=$(openssl rand -hex 24) && printf 'DB_PASSWORD=%s\n' "$password" > .env)
fi
docker compose up -d --build
docker compose ps
```

The checked-in configuration publishes only `127.0.0.1:8080`. PostgreSQL 17 stays on the project network. Stop with `docker compose down` to keep the data. Use a separate project name with `-p` for a fresh demo.

### Try the API

Open [Swagger UI](http://127.0.0.1:8080/swagger-ui/index.html) or run these commands once the application has started. The GET reads the saved decision.

```sh
api=http://127.0.0.1:8080/api/v1/transactions
curl -i "$api/evaluate" -H 'Content-Type: application/json' -d '{
  "id":"tx-demo-001","cardId":"card-demo-001","amount":10000.01,
  "country":"BG","timestamp":"2026-12-28T12:00:00Z"
}'
curl -i "$api/tx-demo-001/result"
```

Both return HTTP 200 on a fresh demo with the default rules.

```json
{"transactionId":"tx-demo-001","riskScore":40,"decision":"REVIEW","triggeredRules":[{"code":"HIGH_AMOUNT","points":40,"reason":"Amount exceeds EUR limit"}]}
```

Repeat the POST unchanged to see the same result. Change the amount to 10000.02 while keeping the ID to get HTTP 409. The GET still returns the first decision.

## Contract

[OpenAPI schema](http://127.0.0.1:8080/v3/api-docs) · [Request validation](src/main/java/io/github/AndreyKhalin/Input.java)

- Both endpoints produce JSON only. Send `Accept: application/json` or omit the header. With `Accept: text/plain` the server returns 406 before evaluating or saving a transaction. The 406 response may have no JSON body.
- JSON object with exactly the five fields above, up to 4096 bytes. IDs are 1–64 ASCII letters, digits, hyphens or underscores. Country matches `[A-Z]{2}`, including fictional codes. EUR amounts are JSON numbers from 0.01 to 9999999999999999.99, exact cents only. UTC timestamps use `YYYY-MM-DDTHH:mm:ss[.ffffff]Z`, years 2000–2099, up to six fractional digits.
- Invalid input returns 400, a missing result 404 and changed input for an existing ID 409. All decisions including BLOCK return 200. Identical retries return the saved decision even after policy changes. 10.0 and 10.00 compare equal.
- The service checks that stored results contain `transactionId`, `riskScore` (0–100), `decision` and `triggeredRules` and that the ID matches the row. The score must equal the recorded rule contributions capped at 100. Replay rejects decisions impossible under every valid pair of integer thresholds (1 ≤ review < block ≤ 100). It never applies the current thresholds. Internal failures, including invalid stored results and SQL `CHECK` violations, return 500 with `{"error":"Internal server error"}`. An unavailable database returns 503.
- Educational defaults in [application.properties](src/main/resources/application.properties), overridable at startup, e.g. RULES_LIMIT=5000. HIGH_AMOUNT above 10000 adds 40, DEMO_COUNTRY in ZZ adds 40, VELOCITY above five attempts including this one adds 50. Cap 100. ALLOW below 40, REVIEW from 40, BLOCK from 80.
- Only committed attempts on this card in (t−120s,t] plus the current one count. Late arrivals exclude future events and never revise earlier results. Simultaneous events are serialized in lock order. No currency conversion, history retention job, authentication or public exposure.

## Verify

```sh
mvn clean verify
```

Use `mvn test` for the unit tests alone. The full build also creates `target/sentinel.jar`. Failsafe runs SentinelIT (HTTP, restart, concurrency, rollback and outage), DatabaseIsolationIT, ResultMappingIT (serialization failures and rollback after INSERT), KafkaIT and RedisIT with isolated native PostgreSQL, JVM Kafka and native Redis. No Docker required. Inspect target/surefire-reports and target/failsafe-reports.

[GitHub Actions](.github/workflows/verify.yml) runs Maven, builds the Docker image and exercises both Compose configurations on a temporary runner. It checks a REST decision, reads it back after enabling Kafka and Redis, then checks the sixth Kafka decision and the Redis count. There is no deployment step.

The temporary demo and integration tests use `DemoDatabase.application(pg)` from test sources. JDBC and Flyway share one pool bound to the temporary database via `@FlywayDataSource`. DatabaseIsolationIT checks that overriding the JDBC, Flyway or Hikari URL leaves a second database untouched. The packaged application and Compose use normal Spring Boot configuration.

## Optional profiles

For both profiles with Docker, use the same `.env` as in [Persistent PostgreSQL](#persistent-postgresql-with-docker-compose). Stop the temporary demo first if it is running. Wait for the app to start before sending the six events.

```sh
docker compose -f compose.yaml -f compose.extras.yaml up -d --build
# Once the app is ready
sh scripts/generate.sh | docker compose -f compose.yaml -f compose.extras.yaml exec -T kafka /opt/kafka/bin/kafka-console-producer.sh --bootstrap-server kafka:9092 --topic transactions.incoming
curl -i http://127.0.0.1:8080/api/v1/transactions/gen-6/result
```

If the GET returns 404 while the consumer catches up, repeat just the GET. On a fresh database, expect `REVIEW`, 50 points and `VELOCITY`. Running the generator again replays the same six IDs. Stop this setup with `docker compose -f compose.yaml -f compose.extras.yaml down`.

For independently managed local services, use `java -jar target/sentinel.jar` after the Maven build. Export `DB_PASSWORD` for a dedicated demo PostgreSQL instance. The defaults are `DB_USER=sentinel` and `DB_URL=jdbc:postgresql://127.0.0.1:5432/sentinel`. Flyway runs at startup. Never use a shared production database. Match the database error logging settings in [compose.yaml](compose.yaml).

Set `SPRING_PROFILES_ACTIVE` to `kafka`, `redis` or `kafka,redis` before starting the JAR. The defaults are `KAFKA_BROKERS=127.0.0.1:9092`, `REDIS_HOST=127.0.0.1` and `REDIS_PORT=6379`. The temporary demo script always selects `demo`.

### Kafka recovery

The `sentinel` group reads `transactions.incoming`. A successful evaluation commits in PostgreSQL before the consumer advances its offset. The transaction ID makes redelivery safe.

- Invalid inputs and conflicting IDs are rejected with a warning and no retry.
- A storage connection failure or a transient data access error gets five retries after 1, 2, 4, 8 and 15 seconds. A corrupt saved decision or another ordinary processing failure gets two retries, one second apart.
- After exhaustion the consumer waits for Kafka to confirm a copy in `transactions.incoming.DLT` before advancing. A failed DLT write keeps the source record pending. The DLT stores the original synthetic bytes under a `topic:partition:offset` key, without the original key, headers or stack trace.

To inspect the latest DLT offset without printing events, run this from the Compose project directory.

```sh
docker compose -f compose.yaml -f compose.extras.yaml exec -T kafka /opt/kafka/bin/kafka-get-offsets.sh --bootstrap-server kafka:9092 --topic transactions.incoming.DLT
```

This demo uses one broker. A prolonged DB outage can move valid events to the DLT. Review them manually after recovery. Replaying a late event will not revise later scores. DLT copies can repeat after a crash or a lost acknowledgement. See [KafkaIT](src/test/java/io/github/AndreyKhalin/KafkaIT.java) for failure and recovery tests.

### Redis comparison

Redis compares a post-commit sorted set against PostgreSQL. Loss, expiry, out-of-order delivery and downtime can cause mismatches. Redis has no automatic backfill. PostgreSQL supplies the history used for scoring even if Redis is unavailable.

See [walkthrough](docs/walkthrough.md) and [design decisions](docs/decisions.md) in Russian.
