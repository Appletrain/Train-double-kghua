package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.kghua.npcai.service.ShopService;
import com.kghua.npcai.webbridge.WebException;

import java.util.concurrent.atomic.AtomicInteger;

public final class ShopQuoteSelfTest {
    public static void main(String[] args) throws WebException {
        if (ShopHandler.readExpectedPrice(null) != null) throw new AssertionError("Missing quote changed");
        for (int price : new int[]{0, 1, 25, Integer.MAX_VALUE}) {
            if (ShopHandler.readExpectedPrice(new JsonPrimitive(price)) != price) {
                throw new AssertionError("Incorrect quote: " + price);
            }
        }
        for (String invalid : new String[]{"-1", "1.5", "4294967297", "true", "{}", "[1]"}) {
            try {
                ShopHandler.readExpectedPrice(JsonParser.parseString(invalid));
                throw new AssertionError("Accepted invalid quote: " + invalid);
            } catch (WebException expected) {
                // Invalid input must never be treated as an omitted quote.
            }
        }

        // Verify authoritative price forwarding across 0, 1, and higher prices (no hardcoded 1).
        for (int price : new int[]{0, 1, 88, 1314}) {
            JsonObject row = row("item_" + price, price, false, false, 1, 0);
            AtomicInteger forwarded = new AtomicInteger(-1);
            JsonObject res = ShopService.executeBuyValidated(row, price, () -> 500, p -> {
                forwarded.set(p);
                return "ok";
            });
            if (forwarded.get() != price || !res.get("claimed").getAsBoolean()) {
                throw new AssertionError("Expected forwarded price " + price + ", got " + forwarded.get());
            }
        }

        // Verify reprice mismatch rejects cleanly before bridge invocation.
        try {
            ShopService.executeBuyValidated(row("reprice", 50, false, false, 5, 0), 25, () -> 100, p -> {
                throw new AssertionError("Should not invoke bridge when price changed");
            });
            throw new AssertionError("Expected E_VALIDATION on price mismatch");
        } catch (WebException expected) {
            if (!"E_VALIDATION".equals(expected.code)) {
                throw new AssertionError("Unexpected error code: " + expected.code);
            }
        }

        // Verify sold-out rejection before bridge invocation.
        try {
            ShopService.executeBuyValidated(row("limited", 10, false, true, 3, 3), 10, () -> 100, p -> {
                throw new AssertionError("Should not invoke bridge when sold out");
            });
            throw new AssertionError("Expected E_VALIDATION on sold-out item");
        } catch (WebException expected) {
            if (!"E_VALIDATION".equals(expected.code)) {
                throw new AssertionError("Unexpected error code: " + expected.code);
            }
        }

        // Verify bridge-side price_changed and sold_out error mapping.
        for (String code : new String[]{"price_changed", "sold_out"}) {
            try {
                ShopService.executeBuyValidated(row("edge", 12, false, false, 1, 0), 12, () -> 0, p -> code);
                throw new AssertionError("Expected exception for code " + code);
            } catch (WebException expected) {
                if (!"E_VALIDATION".equals(expected.code)) {
                    throw new AssertionError("Unexpected error code for " + code + ": " + expected.code);
                }
            }
        }
    }

    private static JsonObject row(String id, int price, boolean owned, boolean limited, int limitCount, int used) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("price", price);
        o.addProperty("owned", owned);
        o.addProperty("limited", limited);
        o.addProperty("limitCount", limitCount);
        o.addProperty("used", used);
        return o;
    }
}
