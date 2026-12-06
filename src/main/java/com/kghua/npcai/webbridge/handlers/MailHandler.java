package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonObject;
import com.kghua.npcai.service.MailService;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.HandlerUtil;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

/**
 * 邮件命令（habitrain 邮箱互通）：
 * inbox/unreadCount（离线可读）/ claim/claimAll（必须在线）
 * publish（管理员，复刻游戏内 sendMailToPlayers）
 */
public class MailHandler implements CommandDispatcher.Handler {

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        String gameId = HandlerUtil.requireGameId(args);
        return switch (cmd) {
            case "mail.inbox" -> MailService.inbox(server, gameId);
            case "mail.unreadCount" -> MailService.unreadCount(server, gameId);
            case "mail.claim" -> MailService.claim(server, gameId,
                HandlerUtil.optString(args, "id", ""));
            case "mail.claimAll" -> MailService.claimAll(server, gameId);
            case "mail.publish" -> {
                HandlerUtil.requireAdmin(server, gameId);
                yield MailService.publish(server, gameId,
                    HandlerUtil.optString(args, "title", ""),
                    HandlerUtil.optString(args, "content", ""),
                    cards(args),
                    integer(args, "lotteryCount", 0),
                    integer(args, "kcoins", 0),
                    integer64(args, "startAt", 0),
                    integer64(args, "endAt", 0),
                    integer(args, "sendMode", 0),
                    HandlerUtil.stringList(args, "playerNames"),
                    operationId(args));
            }
            case "mail.bindQuestionnaire" -> {
                HandlerUtil.requireAdmin(server, gameId);
                yield MailService.bindQuestionnaire(server, gameId,
                    HandlerUtil.optString(args, "questionnaireId", ""),
                    HandlerUtil.optString(args, "title", ""),
                    HandlerUtil.optString(args, "content", ""),
                    cards(args),
                    integer(args, "lotteryCount", 0),
                    integer64(args, "endAt", 0));
            }
            default -> throw new WebException("E_UNSUPPORTED", "未支持的命令: " + cmd);
        };
    }

    static String operationId(JsonObject args) throws WebException {
        var value = args.get("operationId");
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
                || value.getAsString().isBlank() || value.getAsString().length() > 256)
            throw new WebException("E_VALIDATION", "operationId 必须为1至256字符的非空字符串");
        return value.getAsString();
    }

    static long integer64(JsonObject args, String key, long fallback) throws WebException {
        if (!args.has(key)) return fallback;
        try {
            var value = args.get(key);
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber())
                throw new IllegalArgumentException("Not a JSON number");
            return value.getAsBigDecimal().longValueExact();
        } catch (RuntimeException invalid) {
            throw new WebException("E_VALIDATION", key + " 必须为范围内整数");
        }
    }

    static int integer(JsonObject args, String key, int fallback) throws WebException {
        long value = integer64(args, key, fallback);
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE)
            throw new WebException("E_VALIDATION", key + " 整数超出范围");
        return (int) value;
    }

    static int[] cards(JsonObject args) throws WebException {
        if (!args.has("cards") || args.get("cards").isJsonNull()) return null;
        if (!args.get("cards").isJsonArray() || args.getAsJsonArray("cards").size() != 4)
            throw new WebException("E_VALIDATION", "cards 必须恰好包含4个整数，不会截断附件");
        int[] cards = new int[4];
        for (int i = 0; i < cards.length; i++) {
            JsonObject entry = new JsonObject();
            entry.add("cards", args.getAsJsonArray("cards").get(i));
            cards[i] = integer(entry, "cards", 0);
        }
        return cards;
    }
}
