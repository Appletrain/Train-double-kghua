package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.kghua.npcai.NpcAiMod;
import com.kghua.npcai.data.CerebellumStorage;
import com.kghua.npcai.data.CompensationSettings;
import com.kghua.npcai.data.CompensationSettingsStore;
import com.kghua.npcai.network.SyncCompensationSettingsPacket;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.HandlerUtil;
import com.kghua.npcai.webbridge.WebException;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 被小脑补偿（网站 /admin 补偿板块）：
 * - compensation.get  补偿内容设置 + 被小脑玩家表单（前30，与游戏内管理端一致）
 * - compensation.set  修改补偿内容（缺失键不覆盖）→ 保存 + 广播游戏内管理端
 * - compensation.send 对指定被脑玩家发放补偿邮件（在线立即/离线排队，与游戏内 [补发] 同一逻辑）
 */
public class CompensationHandler implements CommandDispatcher.Handler {

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        String gameId = HandlerUtil.requireGameId(args);
        return switch (cmd) {
            case "compensation.get" -> {
                HandlerUtil.requireAdmin(server, gameId);
                yield getData();
            }
            case "compensation.set" -> {
                HandlerUtil.requireAdmin(server, gameId);
                JsonObject patch = args.has("settings") && args.get("settings").isJsonObject()
                    ? args.getAsJsonObject("settings") : new JsonObject();
                CompensationSettings s = applySettingsPatch(patch, CompensationSettingsStore.getSettings());
                CompensationSettingsStore.setSettings(s);
                broadcastSettings(server, s);
                yield getData();
            }
            case "compensation.send" -> {
                HandlerUtil.requireAdmin(server, gameId);
                UUID uuid = HandlerUtil.requireUuid(args, "uuid");
                int beCount = MailHandler.integer(args, "beCount", 0);
                NpcAiMod.CompensationSendResult r = NpcAiMod.sendCompensation(server, uuid, beCount,
                    MailHandler.operationId(args));
                if (!r.ok()) {
                    throw new WebException("E_VALIDATION", r.message());
                }
                JsonObject o = new JsonObject();
                o.addProperty("ok", true);
                o.addProperty("queued", r.queued());
                o.addProperty("name", r.name());
                o.addProperty("message", r.message());
                yield o;
            }
            default -> throw new WebException("E_UNSUPPORTED", "未支持的命令: " + cmd);
        };
    }

    /** 与游戏内管理端补偿表单一致：设置 + 被脑玩家列表（前30，按次数降序） */
    public static JsonObject getData() {
        CompensationSettings s = CompensationSettingsStore.getSettings();
        JsonObject r = new JsonObject();
        r.add("settings", s.toJson());
        r.add("beCerebellumed", beCerebellumedList(30));
        return r;
    }

    /** 与游戏内 buildBeCerebellumed 同逻辑：被脑统计降序取前 max 条 */
    public static JsonArray beCerebellumedList(int max) {
        Map<UUID, Integer> counts = CerebellumStorage.getAllBeCerebellumedCounts();
        List<Map.Entry<UUID, Integer>> sorted = new ArrayList<>(counts.entrySet());
        sorted.sort(Comparator.<Map.Entry<UUID, Integer>>comparingInt(Map.Entry::getValue).reversed()
            .thenComparing(e -> e.getKey().toString()));
        JsonArray arr = new JsonArray();
        int n = Math.min(sorted.size(), max);
        for (int i = 0; i < n; i++) {
            Map.Entry<UUID, Integer> e = sorted.get(i);
            JsonObject o = new JsonObject();
            o.addProperty("uuid", e.getKey().toString());
            String name = CerebellumStorage.getBeCerebellumedName(e.getKey());
            o.addProperty("name", name == null ? e.getKey().toString().substring(0, 8) : name);
            o.addProperty("count", e.getValue());
            arr.add(o);
        }
        return arr;
    }

    /** 缺失键不覆盖（网站整包提交，兼容未来新增字段）；严格校验精确非负整数与单封附件上限。 */
    public static CompensationSettings applySettingsPatch(JsonObject patch, CompensationSettings base)
            throws WebException {
        CompensationSettings s = new CompensationSettings();
        s.setKillerCards(nonNegativeInt(patch, "killerCards", base.getKillerCards()));
        s.setCivilianCards(nonNegativeInt(patch, "civilianCards", base.getCivilianCards()));
        s.setNeutralCards(nonNegativeInt(patch, "neutralCards", base.getNeutralCards()));
        s.setNeutralForKillerCards(nonNegativeInt(patch, "neutralForKillerCards", base.getNeutralForKillerCards()));
        s.setLottery(nonNegativeInt(patch, "lottery", base.getLottery()));
        s.setAutoThreshold(nonNegativeInt(patch, "autoThreshold", base.getAutoThreshold()));
        try {
            com.kghua.npcai.mailbridge.MailBridge.validateAttachments(s.toCardsArray());
        } catch (IllegalArgumentException e) {
            throw new WebException("E_VALIDATION", e.getMessage());
        }
        return s;
    }

    private static int nonNegativeInt(JsonObject patch, String key, int fallback) throws WebException {
        int val = MailHandler.integer(patch, key, fallback);
        if (val < 0) {
            throw new WebException("E_VALIDATION", key + " 不能为负数");
        }
        return val;
    }

    /** 保存后广播给游戏内管理端（管理端打开补偿页时实时刷新） */
    private void broadcastSettings(MinecraftServer server, CompensationSettings s) {
        SyncCompensationSettingsPacket pkt = new SyncCompensationSettingsPacket(s);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            ServerPlayNetworking.send(player, pkt);
        }
    }
}
