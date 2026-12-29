package io.github.AndreyKhalin;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TransactionTest {
    private static final String ID = "tx-001";
    private static final String CARD_ID = "card-001";
    private static final BigDecimal AMOUNT = new BigDecimal("120.50");
    private static final String COUNTRY = "BG";
    private static final Instant TIMESTAMP = Instant.parse("2026-01-01T12:00:00Z");

    @Test
    void preservesAllFields() {
        Transaction transaction = new Transaction(ID, CARD_ID, AMOUNT, COUNTRY, TIMESTAMP);

        assertEquals(ID, transaction.getId());
        assertEquals(CARD_ID, transaction.getCardId());
        assertEquals(AMOUNT, transaction.getAmount());
        assertEquals(COUNTRY, transaction.getCountry());
        assertEquals(TIMESTAMP, transaction.getTimestamp());
    }

    @Test
    void toStringOmitsCardId() {
        Transaction transaction = new Transaction(ID, CARD_ID, AMOUNT, COUNTRY, TIMESTAMP);
        String text = transaction.toString();

        assertFalse(text.contains(CARD_ID));
        assertFalse(text.contains("cardId"));
    }

    @Test
    void acceptsSingleCharacterIdsAndSmallPositiveAmount() {
        BigDecimal amount = new BigDecimal("0.000001");
        Transaction transaction = new Transaction("1", "x", amount, "AA", Instant.MIN);

        assertEquals("1", transaction.getId());
        assertEquals("x", transaction.getCardId());
        assertEquals(amount, transaction.getAmount());
        assertEquals("AA", transaction.getCountry());
        assertEquals(Instant.MIN, transaction.getTimestamp());
    }

    @Test
    void acceptsUpperAlphabetAndInstantBoundaries() {
        Transaction transaction = new Transaction(ID, CARD_ID, AMOUNT, "ZZ", Instant.MAX);

        assertEquals("ZZ", transaction.getCountry());
        assertEquals(Instant.MAX, transaction.getTimestamp());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "   ", "\t\n"})
    void rejectsBlankOrNullId(String id) {
        var error = assertThrows(IllegalArgumentException.class,
                () -> new Transaction(id, CARD_ID, AMOUNT, COUNTRY, TIMESTAMP));
        assertEquals("Transaction ID must not be null or blank", error.getMessage());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "   ", "\t\n"})
    void rejectsBlankOrNullCardId(String cardId) {
        var error = assertThrows(IllegalArgumentException.class,
                () -> new Transaction(ID, cardId, AMOUNT, COUNTRY, TIMESTAMP));
        assertEquals("Card ID must not be null or blank", error.getMessage());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"0", "0.00", "-0.000001", "-100"})
    void rejectsNullOrNonPositiveAmount(BigDecimal amount) {
        var error = assertThrows(IllegalArgumentException.class,
                () -> new Transaction(ID, CARD_ID, amount, COUNTRY, TIMESTAMP));
        assertEquals("Amount must be greater than zero", error.getMessage());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"B", "BGR", "bg", "Bg", "bG", "БГ", "B1", "B-", "  ", " BG", "BG "})
    void rejectsInvalidCountry(String country) {
        var error = assertThrows(IllegalArgumentException.class,
                () -> new Transaction(ID, CARD_ID, AMOUNT, country, TIMESTAMP));
        assertEquals("Country must consist of two uppercase Latin letters", error.getMessage());
    }

    @Test
    void rejectsNullTimestamp() {
        var error = assertThrows(IllegalArgumentException.class,
                () -> new Transaction(ID, CARD_ID, AMOUNT, COUNTRY, null));
        assertEquals("Timestamp must not be null", error.getMessage());
    }
}
