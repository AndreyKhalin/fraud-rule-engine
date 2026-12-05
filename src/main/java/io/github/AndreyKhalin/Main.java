package io.github.AndreyKhalin;//TIP To <b>Run</b> code, press <shortcut actionId="Run"/> or
// click the <icon src="AllIcons.Actions.Execute"/> icon in the gutter.

import java.math.BigDecimal;
import java.time.Instant;
public class Main {
    public static void main(String[] args) {
        Transaction transaction = new Transaction(
                "tx-001", "card-001", new BigDecimal("120.50"), "BG", Instant.now());
        System.out.println(transaction);
    }
}
