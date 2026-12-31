# Один запрос от HTTP до PostgreSQL

Выбери один способ запуска из [README](../README.md#run-locally). Все три используют порт 8080.

| Что хочешь проверить | Как запустить | Где смотреть результат |
|---|---|---|
| Пошаговая отладка | `sh scripts/demo.sh` или `LocalDemo.main` в IntelliJ в режиме Debug | GET, пока временная база открыта |
| Сохранение после перезапуска | Подготовь `.env` по README и выполни `docker compose up -d --build` | GET и SQL в контейнере `db` |
| События Kafka и счётчик Redis | [Расширенный Compose](../README.md#optional-profiles) с тем же `.env` | GET для `gen-6` после запуска генератора |

Для примера ниже удобнее начать с пустой временной базы. В `DemoDatabase.application(pg)` Spring получает один пул соединений для приложения и миграций Flyway. Оставь процесс открытым и отправь запрос через [Swagger UI](http://127.0.0.1:8080/swagger-ui/index.html). Если хочешь увидеть ту же запись через SQL в Docker, с самого начала запускай пример в Compose. Эти базы независимы.

## Первая попытка

Отправь POST на `/api/v1/transactions/evaluate` с `Content-Type: application/json`. Оба метода API отвечают в JSON. Можно указать `Accept: application/json` или опустить этот заголовок. С `Accept: text/plain` запрос получит 406 ещё до оценки. При 406 тело может быть пустым.

```json
{
  "id": "tx-demo-001",
  "cardId": "card-demo-001",
  "amount": 10000.01,
  "country": "BG",
  "timestamp": "2026-12-28T12:00:00Z"
}
```

1. При запуске `Main.policy` создаёт объект настроек. `Main.engine` вызывает `Policy.engine` и передаёт три правила в конструктор движка. Spring подставляет этот движок в конструктор `EvaluationService`, а сервис в `Api`. Это внедрение зависимостей. Для теста `EngineTest.injectedRule` собирает движок вручную.
2. `Api.evaluate` читает до 4097 байт, включая один байт для обнаружения превышения. `Input.parse` видит пять полей. Сумма равна BigDecimal 10000.01, scale равен 2. Время в UTC равно Instant 2026-12-28T12:00:00Z. Конструктор `Transaction` проверяет положительность и формат страны. Лимит правил здесь не проверяется.
3. Spring открывает транзакцию БД перед вызовом `EvaluationService.evaluate`. Метод `lock(1, "tx-demo-001")` ждёт освобождения идентификатора. `find` возвращает Optional.empty(). Optional позволяет явно представить отсутствие значения. Второй вызов `lock(2, "card-demo-001")` защищает историю карты.
4. В запрос подсчёта попадают карта и границы (11:58:00Z, 12:00:00Z] за 28 декабря 2026 года. На пустой базе previous = 0. В этой переменной текущей операции ещё нет.
5. `Engine.evaluate` вызывает `FraudRule.evaluate` трижды. Лямбда — короткая реализация единственного метода интерфейса. Для суммы compareTo(10000) даёт 1, поэтому `Policy.hit` возвращает Optional с HIGH_AMOUNT и 40 баллами. В наборе [ZZ] нет BG. Для частоты 0 >= 5 ложно. Два пустых Optional ничего не добавляют через ifPresent. Размер hits равен 1, score = min(100, 40) = 40. Проверка 40 >= 80 ложна, 40 >= 40 истинна. Решение REVIEW.
6. `EvaluationService.evaluate` сериализует Result и выполняет INSERT. В таблице attempts теперь одна строка. Поля id, card_id, amount, country, occurred_at содержат tx-demo-001, card-demo-001, 10000.01, BG и тот же момент UTC. В result лежит JSONB со всеми полями ответа. Событие AttemptSaved содержит windowCount = 1. После успешного commit блокировки снимаются. При профиле redis вызывается `RedisWindow.compare`.
7. Spring превращает Result в тело HTTP 200. Record автоматически создаёт методы чтения вроде riskScore(). Список причин скопирован через List.copyOf, поэтому код снаружи не может дописать четвёртое правило в готовый ответ.

```json
{"transactionId":"tx-demo-001","riskScore":40,"decision":"REVIEW","triggeredRules":[{"code":"HIGH_AMOUNT","points":40,"reason":"Amount exceeds EUR limit"}]}
```

Если ты с самого начала выполняешь пример в Compose, посмотри запись следующей командой. У `LocalDemo` отдельная временная база.

```sh
docker compose exec db psql -U sentinel -d sentinel -c "SELECT id, amount, occurred_at AT TIME ZONE 'UTC', result FROM attempts WHERE id='tx-demo-001'"
```

## Повтор

Отправь тот же POST. Теперь `find` возвращает Saved. В `Saved.matches` совпадают карта, сумма, страна и время. Ветка saved.isPresent() возвращает сохранённый Result. Запрос истории, вызов Engine, INSERT и событие пропускаются. Ответ снова HTTP 200 с тем же JSON. Измени сумму на 10000.02 при том же id и получишь 409. GET `/api/v1/transactions/tx-demo-001/result` по-прежнему вернёт исходные 40 баллов. Тест `SentinelIT.demoReplayAndRestart` дополнительно меняет историю и заново запускает контекст приложения с той же базой.

При чтении проверяются обязательные поля результата. Здесь `transactionId` совпадает с ключом `tx-demo-001`, а `riskScore` равен 40 и попадает в диапазон 0–100. Сервис сохраняет прежнее решение, даже если порог REVIEW изменился. При повреждении результата клиент получит 500 и `{"error":"Internal server error"}`, при недоступности БД — 503.

## Пять точек останова

| Метод и строка | Что посмотреть |
|---|---|
| Input.parse, return new Transaction | amount, timestamp и root.size() |
| EvaluationService.evaluate, if (saved.isPresent()) | пустой Optional при первом запросе, Saved при повторе |
| EvaluationService.evaluate, engine.evaluate | previous = 0, time и policy.seconds() = 120 |
| Engine.evaluate, int score | hits содержит только HIGH_AMOUNT |
| EvaluationService.evaluate, events.publishEvent | result уже записан, commit ещё впереди |

Маршрут чтения от простого к сложному — Transaction и TransactionTest, затем FraudRule, RuleResult, Result, Policy, Engine и EngineTest. Дальше читай Main, Api и Input. Сопоставь EvaluationService с V1__attempts.sql и SentinelIT. В конце открой Incoming и RedisWindow рядом с их тестами.

## Пять вопросов для собеседования

1. Почему 10000.00 не вызывает HIGH_AMOUNT?
2. Почему у шестой попытки previous равен пяти?
3. Какая гонка останется при одном PRIMARY KEY?
4. Что произойдёт при падении между commit PostgreSQL и подтверждением Kafka?
5. Почему Redis иногда показывает меньше попыток?

## Три упражнения

1. Сделай порог суммы включительным. Для 10000.00 из BG ожидается REVIEW и 40.
2. Добавь AA в демонстрационный набор. Для новой карты, AA и 1 EUR ожидается REVIEW и 40.
3. Уменьши окно до 60 секунд. После попыток на секундах 0, 20, 40, 60 и 80 операция на секунде 119 должна дать ALLOW для 10 EUR из BG.

---

## Ответы

1. compareTo возвращает 0 для численно равных сумм. Условие требует положительного результата.
2. SQL читает прошлые записи. Текущая ещё не вставлена. Условие previous >= 5 эквивалентно previous + 1 > 5.
3. Две разные операции могут одновременно увидеть четыре строки и обе получить ALLOW. Общий ключ блокировки карты заставляет вторую дождаться первой.
4. Возможна повторная доставка. По идентификатору сервис найдёт уже зафиксированное решение.
5. Redis мог быть выключен, ключ мог истечь или позднему событию понадобилась уже удалённая часть истории.

### Решения упражнений

1. В Policy.engine замени > 0 на >= 0. Первой границу проверяет строка 10000.00 в EngineTest.acceptance. Обновляй ожидания только при согласованном изменении контракта.
2. Установи RULES_COUNTRIES=ZZ,AA перед запуском. Проверь с новым id, поскольку повтор возвращает старое решение.
3. Установи RULES_SECONDS=60. В интервале (59,119] останутся две предыдущие попытки. Вместе с текущей их три.
