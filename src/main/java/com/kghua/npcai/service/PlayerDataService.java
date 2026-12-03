package com.kghua.npcai.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.habitrain.lottery.api.player.HabiSkinPlayerApi;
import com.habitrain.lottery.api.skin.SkinDefinition;
import com.habitrain.lottery.api.skin.SkinQuality;
import com.kghua.npcai.data.CerebellumStorage;
import com.kghua.npcai.webbridge.OfflineUuid;
import io.wifi.starrailexpress.progression.ProgressionDataManager;
import io.wifi.starrailexpress.progression.ProgressionState;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.ReadOnlyScoreInfo;
import net.minecraft.world.scores.ScoreHolder;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * 个人数据聚合（网站 stats.mine/skins.mine）：
 * 战绩 + 小脑（计分板权威）+ 4 身份卡 + 金币/抽奖次数 + 各类皮肤。
 * 战绩/小脑/金币/皮肤离线可读（habitrain 落盘即权威快照：上线 onPlayerJoin 同步、下线 onPlayerQuit
 * 保存，网站随时读到最近一次在线状态）；身份卡依赖 SRE 在线内存态，离线时缺省。
 *
 * <p>2.6.1（09-17）：皮肤清单改由作者 API 驱动（{@link HabiSkinPlayerApi#unlockedAll} +
 * {@link SkinDefinition#SUPPORTED_TYPES}），硬编码的 SKIN_TYPES 常量已删——
 * 作者以后注册新的皮肤类型（帽子就是这么进来的），这里不用再改一行。
 *
 * <p>3.0.0（09-29）：上游换血后金币与抽数不复存在，`economy` 只剩绿苹果；
 * 皮肤的颜色/品质/中文名改问 {@link HabiAssets}/{@link LangDict}（不再走 SRE 的 ItemSkinManager，
 * 它对新一代内容包恒返回灰色），键统一成 **wire 类型**（revolver → gun），与网站既有图标对齐。
 */
public final class PlayerDataService {

    private PlayerDataService() {}

    public static JsonObject mine(MinecraftServer server, String gameId) {
        JsonObject r = new JsonObject();
        r.addProperty("gameId", gameId);
        ServerPlayer player = server.getPlayerList().getPlayerByName(gameId);
        r.addProperty("online", player != null);

        // 战绩：O 键同源（离线读盘）
        r.add("stats", StatsService.getStats(server, gameId));

        // 小脑：计分板权威（kgxnbang=当前次数, kgxnbang_punish=惩罚次数）+ 待执行
        JsonObject cer = new JsonObject();
        cer.addProperty("current", scoreboardValue(server, gameId, "kgxnbang"));
        cer.addProperty("punish", scoreboardValue(server, gameId, "kgxnbang_punish"));
        cer.addProperty("pending", CerebellumStorage.getPendingCount(OfflineUuid.of(gameId)));
        r.add("cerebellum", cer);

        // 身份卡：仅在线（SRE 进度数据无落盘）——SRE 的类，与本次 habitrain API 迁移无关
        if (player != null) {
            r.add("cards", cardsOf(player));
        }
        // 绿苹果/皮肤：habitrain 落盘离线可读（走作者 API，在线离线同源）
        UUID uuid = uuidOf(gameId);
        JsonObject eco = new JsonObject();
        eco.addProperty("greenApples", HabiAssets.greenApples(uuid));
        r.add("economy", eco);
        r.add("skins", skinsOf(server, uuid));
        return r;
    }

    /** skins.mine：各类皮肤（name + color，default 恒有；离线读 habitrain 落盘） */
    public static JsonObject skinsOnly(MinecraftServer server, String gameId) {
        return skinsOf(server, uuidOf(gameId));
    }

    /** 4 种身份卡数量（顺序：杀手/平民/独赢中立/杀手中立，与进度背包一致） */
    private static JsonObject cardsOf(ServerPlayer player) {
        ProgressionState state = ProgressionDataManager.get(player);
        JsonObject cards = new JsonObject();
        cards.addProperty("killer", state.factionCards.getOrDefault(ProgressionState.FactionCardType.KILLER, 0));
        cards.addProperty("civilian", state.factionCards.getOrDefault(ProgressionState.FactionCardType.CIVILIAN, 0));
        cards.addProperty("neutral", state.factionCards.getOrDefault(ProgressionState.FactionCardType.NEUTRAL, 0));
        cards.addProperty("neutralForKiller",
            state.factionCards.getOrDefault(ProgressionState.FactionCardType.NEUTRAL_FOR_KILLER, 0));
        return cards;
    }

    /**
     * 皮肤列表（作者 API 权威：unlockedAll 已按 canonical 归并）。
     *
     * ★ 键一律是 **wire 类型**（revolver → gun）。上游注册表与落盘都用 canonical（revolver），
     * 但网站上已有 300+ 张 {@code gun_<id>.png} 图标与历史挂牌数据——换成 revolver 会一次性废掉它们。
     * 换算只在这里做一次（{@link LangDict#wire}），网站永远只看到 gun。
     *
     * 类型清单 = 作者注册的全部类型（{@code SkinDefinition.SUPPORTED_TYPES}）∪ 该玩家实际拥有的类型：
     * 「作者注册类型」这一层是给网站前端的硬约束——「我的」页面直接 mine.skins![t.key].map(...)，
     * 少一个键整页就崩；而 unlockedAll 只列出「有解锁记录」的类型，新玩家会一个键都没有。
     *
     * ★ 颜色/品质/中文名一律问 {@link HabiSkinApi} 与 {@link LangDict}，不再走 SRE 的
     * {@code ItemSkinManager}——内容包换成 habitrain_skins + pifu 之后，SRE 侧不再注册这些皮肤，
     * 旧写法对每一张都恒返回灰色（而且换血前它也只认 SRE 自己的命名空间）。
     */
    private static JsonObject skinsOf(MinecraftServer server, UUID uuid) {
        Map<String, List<String>> owned = safeUnlocked(uuid);
        Set<String> types = new TreeSet<>();
        for (String t : SkinDefinition.SUPPORTED_TYPES) {
            types.add(LangDict.wire(LangDict.canonical(t)));
        }
        for (String t : owned.keySet()) {
            types.add(LangDict.wire(LangDict.canonical(t)));
        }

        JsonObject skins = new JsonObject();
        for (String type : types) {
            JsonArray arr = new JsonArray();
            arr.add(skinEntry(server, type, "default"));
            for (String name : owned.getOrDefault(canonicalOf(type), List.of())) {
                if (name == null || "default".equalsIgnoreCase(name)) continue;
                arr.add(skinEntry(server, type, name));
            }
            skins.add(type, arr);
        }
        return skins;
    }

    /** wire 类型 → 上游用的 canonical（gun → revolver），用于回查玩家资产 */
    private static String canonicalOf(String wireType) {
        return LangDict.canonical(wireType);
    }

    /** 单条皮肤：id + 中文名 + 颜色 + 品质（网站按 type/id 拼图标、按品质上色） */
    private static JsonObject skinEntry(MinecraftServer server, String type, String name) {
        JsonObject s = new JsonObject();
        s.addProperty("name", name);
        s.addProperty("label", LangDict.skinName(server, type, name));
        SkinDefinition def = HabiAssets.skin(canonicalOf(type), name).orElse(null);
        s.addProperty("color", def != null ? def.color() : 0x9E9E9E);
        SkinQuality q = def == null ? null : def.quality();
        s.addProperty("quality", q == null ? "" : q.id());
        return s;
    }

    private static Map<String, List<String>> safeUnlocked(UUID uuid) {
        try {
            Map<String, List<String>> m = HabiSkinPlayerApi.unlockedAll(uuid);
            return m == null ? Map.of() : m;
        } catch (Throwable t) {
            return Map.of();
        }
    }

    /** 计分板只读取值（未上榜=0；不存在该 objective=0） */
    private static int scoreboardValue(MinecraftServer server, String name, String objectiveName) {
        try {
            Objective obj = server.getScoreboard().getObjective(objectiveName);
            if (obj == null) return 0;
            ReadOnlyScoreInfo info = server.getScoreboard().getPlayerScoreInfo(ScoreHolder.forNameOnly(name), obj);
            return info == null ? 0 : info.value();
        } catch (Exception ignored) {
            return 0;
        }
    }

    // UUID 工具引用保持与 OfflineUuid 一致，避免手写 MD5
    static UUID uuidOf(String gameId) {
        return OfflineUuid.of(gameId);
    }
}
