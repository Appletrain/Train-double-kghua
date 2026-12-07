package com.kghua.npcai.service;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.kghua.npcai.webbridge.WebException;

/** Asset mutations must not truncate fractions, wrap overflows, or default malformed input. */
public final class SettlementArguments {
    private SettlementArguments() {}

    public static int integer(JsonObject args, String key, int defaultValue) throws WebException {
        long value = longInteger(args, key, defaultValue);
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw invalid(key);
        }
        return (int) value;
    }

    public static long longInteger(JsonObject args, String key, long defaultValue) throws WebException {
        if (!args.has(key)) return defaultValue;
        JsonElement value = args.get(key);
        try {
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) throw invalid(key);
            return value.getAsBigDecimal().longValueExact();
        } catch (ArithmeticException | NumberFormatException failure) {
            throw invalid(key);
        }
    }

    private static WebException invalid(String key) {
        return new WebException("E_VALIDATION", "参数必须是范围内的整数: " + key);
    }
}
