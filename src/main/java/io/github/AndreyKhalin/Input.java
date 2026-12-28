package io.github.AndreyKhalin;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.*;
import java.util.regex.Pattern;

final class Input {
    static final int MAX_BYTES = 4096;
    private static final Pattern ID = Pattern.compile("[a-zA-Z0-9_-]{1,64}");
    private static final Pattern TIME = Pattern.compile("20[0-9]{2}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,6})?Z");
    private static final ObjectReader JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .readerFor(JsonNode.class);

    static class Invalid extends RuntimeException {}

    static String id(String value) {
        if (value == null || !ID.matcher(value).matches()) throw new Invalid();
        return value;
    }

    static Transaction parse(byte[] bytes) {
        if (bytes == null || bytes.length > MAX_BYTES) throw new Invalid();
        try {
            JsonNode root = JSON.readValue(bytes);
            if (!root.isObject() || root.size() != 5 || !root.path("amount").isNumber()) throw new Invalid();
            BigDecimal amount = root.get("amount").decimalValue();
            if (amount.stripTrailingZeros().scale() > 2 || amount.compareTo(BigDecimal.TEN.pow(16)) >= 0) {
                throw new Invalid();
            }
            String time = root.path("timestamp").textValue();
            if (time == null || !TIME.matcher(time).matches()) throw new Invalid();
            Instant timestamp = LocalDateTime.parse(time.substring(0, time.length() - 1)).toInstant(ZoneOffset.UTC);
            return new Transaction(id(root.path("id").textValue()), id(root.path("cardId").textValue()),
                    amount, root.path("country").textValue(), timestamp);
        } catch (IOException | IllegalArgumentException | DateTimeException | ArithmeticException e) {
            throw new Invalid();
        }
    }
}
