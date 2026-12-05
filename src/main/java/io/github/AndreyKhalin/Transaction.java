package io.github.AndreyKhalin;

import java.math.BigDecimal;
import java.time.Instant;

public class Transaction {
    private final String id;
    private final String cardId;
    private final BigDecimal amount;
    private final String country;
    private final Instant timeStamp;

    public Transaction(String id, String cardId, BigDecimal amount, String country, Instant timeStamp) {
        this.id = id;
        this.cardId = cardId;
        this.amount = amount;
        this.country = country;
        this.timeStamp = timeStamp;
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

    public Instant getTimeStamp() {
        return timeStamp;
    }

    @Override
    public String toString() {
        return "Transaction{" +
                "id='" + id + '\'' +
                ", cardId='" + cardId + '\'' +
                ", amount=" + amount +
                ", country='" + country + '\'' +
                ", timeStamp=" + timeStamp +
                '}';
    }
}
