package com.cowboymod.modifier;

import java.util.UUID;

public final class FortuneWithdrawalTest {
    public static void verify() {
        UUID id = UUID.randomUUID();
        try {
            FortuneHandler.excludeWithdrawal(id, 100);
            checkBonus(id, 500, 0);
            FortuneHandler.excludeWithdrawal(id, 300);
            checkBonus(id, 800, 0);
            FortuneHandler.excludeWithdrawal(id, 200);
            FortuneHandler.excludeWithdrawal(id, 100);
            checkBonus(id, 1200, 15); // Two withdrawals plus a real 100 coin reward.
            checkBonus(id, 900, 0);
            checkBonus(id, 1000, 15);
        } finally {
            FortuneHandler.clearAll();
        }
    }

    private static void checkBonus(UUID id, int balance, int expected) {
        int actual = FortuneHandler.observeBonus(id, balance);
        if (actual != expected) throw new AssertionError("Fortune bonus " + actual + ", expected " + expected);
    }
}
