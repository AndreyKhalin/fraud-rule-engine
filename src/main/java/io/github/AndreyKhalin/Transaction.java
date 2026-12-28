package io.github.AndreyKhalin;

import java.math.BigDecimal;
import java.time.Instant;

public final class Transaction {
    private final String id;
    private final String cardId;
    private final BigDecimal amount;
    private final String country;
    private final Instant timestamp;

    public Transaction(String id, String cardId, BigDecimal amount, String country, Instant timestamp) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Transaction ID must not be null or blank");
        }
        if (cardId == null || cardId.isBlank()) {
            throw new IllegalArgumentException("Card ID must not be null or blank");
        }
        if (amount == null || amount.signum() <= 0) {
            throw new IllegalArgumentException("Amount must be greater than zero");
        }
        if (country == null || !country.matches("[A-Z]{2}")) {
            throw new IllegalArgumentException("Country must consist of two uppercase Latin letters");
        }
        if (timestamp == null) {
            throw new IllegalArgumentException("Timestamp must not be null");
        }

        this.id = id;
        this.cardId = cardId;
        this.amount = amount;
        this.country = country;
        this.timestamp = timestamp;
    }

    public String getId() {
        return id;
    }

    public String getCardId() {
        return cardId;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public String getCountry() {
        return country;
    }

    public Instant getTimestamp() {
        return timestamp;
    }

    @Override
    public String toString() {
        return "Transaction{" +
                "id='" + id + '\'' +
                ", cardId='" + cardId + '\'' +
                ", amount=" + amount +
                ", country='" + country + '\'' +
                ", timestamp=" + timestamp +
                '}';
    }
}
