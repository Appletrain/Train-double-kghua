package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.kghua.npcai.data.CerebellumDetailStore;
import com.kghua.npcai.data.CerebellumSettings;
import com.kghua.npcai.data.CerebellumStorage;
import com.kghua.npcai.service.CerebellumService;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.HandlerUtil;
import net.minecraft.server.MinecraftServer;

import java.util.List;

/**
 * 小脑榜（网站 /admin 与首页）：
 * - cerebellum.board   小脑榜（计分板权威，惩罚降序→当前降序）+ 次数阈值
 * - cerebellum.details 明细最新 30 条（新→旧）
 * - cerebellum.export  导出 markdown（榜 + 明细，格式与游戏内导出一致）
 * - cerebellum.get     设置 + 榜 + 被脑玩家（管理员，网站设置区预填）
 * - cerebellum.set     改设置（缺失键不覆盖）→ 保存（管理员）
 */
public class CerebellumHandler implements CommandDispatcher.Handler {
    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        String gameId = HandlerUtil.requireGameId(args);
        return switch (cmd) {
            case "cerebellum.get" -> {
                HandlerUtil.requireAdmin(server, gameId);
                yield snapshot(server);
            }
            case "cerebellum.set" -> {
                HandlerUtil.requireAdmin(server, gameId);
                JsonObject patch = args.has("settings") && args.get("settings").isJsonObject()
                    ? args.getAsJsonObject("settings") : new JsonObject();
                CerebellumStorage.setSettings(applySettingsPatch(patch));
                yield snapshot(server);
            }
            case "cerebellum.details" -> details();
            case "cerebellum.export" -> CerebellumService.export(server);
            default -> board(server);
        };
    }

    /** 设置 + 榜 + 被脑玩家（网站设置区整包预填/回显） */
    private JsonObject snapshot(MinecraftServer server) {
        JsonObject r = new JsonObject();
        r.add("settings", CerebellumStorage.getSettings().toJson());
        r.add("board", board(server));
        r.add("beCerebellumed", com.kghua.npcai.webbridge.handlers.CompensationHandler.beCerebellumedList(30));
        return r;
    }

    private JsonObject board(MinecraftServer server) {
        JsonObject r = new JsonObject();
        r.addProperty("requiredDeaths", CerebellumStorage.getSettings().getRequiredDeaths());
        r.add("entries", CerebellumService.leaderboard(server));
        return r;
    }

    /** 缺失键不覆盖（网站整包提交，兼容未来新增字段） */
    private CerebellumSettings applySettingsPatch(JsonObject patch) {
        CerebellumSettings base = CerebellumStorage.getSettings();
        CerebellumSettings s = new CerebellumSettings();
        s.setWrongKillInnocentEnabled(base.isWrongKillInnocentEnabled());
        s.setKillerTeamKillNoGrenadeEnabled(base.isKillerTeamKillNoGrenadeEnabled());
        s.setKillerTeamKillGrenadeOnlyEnabled(base.isKillerTeamKillGrenadeOnlyEnabled());
        s.setRequiredDeaths(base.getRequiredDeaths());
        s.setProgressiveEnabled(base.isProgressiveEnabled());
        s.setRecoveryRounds(base.getRecoveryRounds());
        s.setCursedEnabled(base.isCursedEnabled());
        s.setTallEnabled(base.isTallEnabled());
        s.setHemophobiaEnabled(base.isHemophobiaEnabled());
        s.setTaxedEnabled(base.isTaxedEnabled());
        s.setParanoidEnabled(base.isParanoidEnabled());
        s.setHoarseEnabled(base.isHoarseEnabled());
        s.setCardUsePenaltyEnabled(base.isCardUsePenaltyEnabled());
        s.setCardUsePenaltyAmount(base.getCardUsePenaltyAmount());
        if (patch.has("wrongKillInnocentEnabled")) s.setWrongKillInnocentEnabled(patch.get("wrongKillInnocentEnabled").getAsBoolean());
        if (patch.has("killerTeamKillNoGrenadeEnabled")) s.setKillerTeamKillNoGrenadeEnabled(patch.get("killerTeamKillNoGrenadeEnabled").getAsBoolean());
        if (patch.has("killerTeamKillGrenadeOnlyEnabled")) s.setKillerTeamKillGrenadeOnlyEnabled(patch.get("killerTeamKillGrenadeOnlyEnabled").getAsBoolean());
        if (patch.has("requiredDeaths")) s.setRequiredDeaths(patch.get("requiredDeaths").getAsInt());
        if (patch.has("progressiveEnabled")) s.setProgressiveEnabled(patch.get("progressiveEnabled").getAsBoolean());
        if (patch.has("recoveryRounds")) s.setRecoveryRounds(patch.get("recoveryRounds").getAsInt());
        if (patch.has("cursedEnabled")) s.setCursedEnabled(patch.get("cursedEnabled").getAsBoolean());
        if (patch.has("tallEnabled")) s.setTallEnabled(patch.get("tallEnabled").getAsBoolean());
        if (patch.has("hemophobiaEnabled")) s.setHemophobiaEnabled(patch.get("hemophobiaEnabled").getAsBoolean());
        if (patch.has("taxedEnabled")) s.setTaxedEnabled(patch.get("taxedEnabled").getAsBoolean());
        if (patch.has("paranoidEnabled")) s.setParanoidEnabled(patch.get("paranoidEnabled").getAsBoolean());
        if (patch.has("hoarseEnabled")) s.setHoarseEnabled(patch.get("hoarseEnabled").getAsBoolean());
        if (patch.has("cardUsePenaltyEnabled")) s.setCardUsePenaltyEnabled(patch.get("cardUsePenaltyEnabled").getAsBoolean());
        if (patch.has("cardUsePenaltyAmount")) s.setCardUsePenaltyAmount(patch.get("cardUsePenaltyAmount").getAsInt());
        return s;
    }

    private JsonObject details() {
        List<JsonObject> all = CerebellumDetailStore.getAll();
        JsonArray arr = new JsonArray();
        for (int i = Math.max(0, all.size() - 30); i < all.size(); i++) {
            arr.add(all.get(i));
        }
        JsonArray newestFirst = new JsonArray();
        for (int i = arr.size() - 1; i >= 0; i--) {
            newestFirst.add(arr.get(i));
        }
        JsonObject r = new JsonObject();
        r.add("entries", newestFirst);
        return r;
    }
}
