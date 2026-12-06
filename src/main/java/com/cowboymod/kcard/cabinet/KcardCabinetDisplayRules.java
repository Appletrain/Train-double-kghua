package com.cowboymod.kcard.cabinet;

import com.cowboymod.kcard.network.KcardCabinetStateS2C;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kghua.npcai.NpcAiMod;
import com.kghua.npcai.data.AtomicFiles;
import com.kghua.npcai.data.NpcAiPaths;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * K卡展示柜新规则（11-11 用户需求 4）：<b>免费放置 · 展示 24 小时 · 结束后 12 小时放置冷却</b>。
 *
 * <p>旧机制（10-06 起）是「按天付费租位」：网站 {@code kcardCabinet.js} 扣 K币、发租约，
 * mod 只是投影。本版把展示柜的<b>展示状态权威收回 mod</b>（BE 六槽 + 本类冷却表）：
 * 放置/换卡/取下不再产生任何 K币流水，网站只继续负责「持有校验」（{@code kcard.holdings}）。
 * 网站仍会发 {@code kcard.cabinet.state}，但 {@link KcardCabinetHandler} 已改为只把它当
 * 「面板打开信号」，槽位内容一律从 BE 生成（否则每次开柜都会被网站的旧租约覆盖）。
 *
 * <p>规则口径（逐条对齐用户原话）：
 * <ul>
 *   <li>放置免费；每个玩家同一时间<b>只能有一个展示位</b>（全局，跨柜子）；</li>
 *   <li>展示时长固定 24 小时，从<b>第一次放卡</b>开始计时；</li>
 *   <li>展示期间可随意换卡，<b>不重置计时</b>（换卡只改卡片字段，沿用原 expiresAt）；</li>
 *   <li>展示自然到期 → 槽位空出，此后 12 小时内不能再次放置；</li>
 *   <li>主动取下 → 槽位立刻空出，<b>立刻</b>进入 12 小时冷却。</li>
 * </ul>
 *
 * <p><b>离线也准</b>：冷却不靠「到期那一刻写一笔」，而是从 {@code displayUntil + 12h} 推导。
 * 这样即使展示到期时玩家离线 / 区块未加载（BE ticker 不会跑），下次放置判断仍然正确。
 * 只有「主动取下」需要在当下写一条显式 {@code cooldownUntil}。
 *
 * <p>旧版付费租约（BE 里已经存在、带原 expiresAt 的槽）通过 {@link #adoptDisplay} 原样纳入：
 * 玩家付过钱，不提前砍掉；该租约到期后再按新规则进入 12 小时冷却。
 *
 * <p>存储：{@code npctalltome/kcard_cabinet_display.json}，按 gameId 索引（与 BE 的
 * {@code Slot.owner}、网站租约的 {@code owner_game_id} 同口径）。主线程读写，文件极小。
 */
public final class KcardCabinetDisplayRules {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    static {
        NpcAiPaths.registerResetHook(KcardCabinetDisplayRules::resetCache);
    }

    private static Path file() {
        return NpcAiPaths.resolve("kcard_cabinet_display.json");
    }

    private static synchronized void resetCache() {
        PLAYERS.clear();
        loaded = false;
    }

    private static final class Entry {
        long displayUntil;
        long cooldownUntil;
    }

    private static final Map<String, Entry> PLAYERS = new HashMap<>();
    private static boolean loaded = false;

    private KcardCabinetDisplayRules() {}

    /** 当前展示的截止时刻（0 = 没有进行中的展示）。 */
    public static synchronized long activeDisplayUntil(String gameId, long now) {
        if (gameId == null || gameId.isEmpty()) return 0L;
        ensureLoaded();
        Entry e = PLAYERS.get(gameId);
        return e != null && e.displayUntil > now ? e.displayUntil : 0L;
    }

    /**
     * 放置冷却截止时刻（0 = 不在冷却）。正在展示时返回 0（冷却尚未开始；此时由「已有展示位」拦截）。
     * 展示自然到期后 = max(显式 cooldownUntil, displayUntil + 12h)。
     */
    public static synchronized long cooldownUntil(String gameId, long now) {
        if (gameId == null || gameId.isEmpty()) return 0L;
        ensureLoaded();
        Entry e = PLAYERS.get(gameId);
        if (e == null) return 0L;
        if (e.displayUntil > now) return 0L;                 // 正在展示：还不算冷却
        long until = e.cooldownUntil;
        if (e.displayUntil > 0L) {
            until = Math.max(until, e.displayUntil + KcardCabinetStateS2C.COOLDOWN_MS);
        }
        return until > now ? until : 0L;
    }

    /** 首次放卡：从 now 起 24 小时；清掉旧冷却（新周期开始）。 */
    public static synchronized void startDisplay(String gameId, long now) {
        if (gameId == null || gameId.isEmpty()) return;
        ensureLoaded();
        Entry e = PLAYERS.computeIfAbsent(gameId, k -> new Entry());
        e.displayUntil = now + KcardCabinetStateS2C.DISPLAY_MS;
        e.cooldownUntil = 0L;
        save();
    }

    /** 主动取下：立刻进入 12 小时冷却（展示计时作废）。 */
    public static synchronized void endDisplayManually(String gameId, long now) {
        if (gameId == null || gameId.isEmpty()) return;
        ensureLoaded();
        Entry e = PLAYERS.computeIfAbsent(gameId, k -> new Entry());
        e.displayUntil = 0L;
        e.cooldownUntil = now + KcardCabinetStateS2C.COOLDOWN_MS;
        save();
    }

    /**
     * 纳入一条已在 BE 里的展示（旧版付费租约 / 服务器重启后补登）：沿用其 expiresAt 作为
     * 本轮展示截止，不覆盖更晚的现有记录；冷却按 {@code expiresAt + 12h} 推导。
     */
    public static synchronized void adoptDisplay(String gameId, long expiresAt) {
        if (gameId == null || gameId.isEmpty() || expiresAt <= 0L) return;
        ensureLoaded();
        Entry e = PLAYERS.computeIfAbsent(gameId, k -> new Entry());
        if (expiresAt > e.displayUntil) {
            e.displayUntil = expiresAt;
            e.cooldownUntil = 0L;
            save();
        }
    }

    // ---- 磁盘（CabinetBreakReporter 同款模式；主线程、JSON 极小） ----

    private static void ensureLoaded() {
        if (!loaded) load();
    }

    private static void load() {
        loaded = true;
        PLAYERS.clear();
        Path file = file();
        if (!Files.exists(file)) return;
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            JsonObject root = JsonParser.parseString(text).getAsJsonObject();
            if (root.has("players") && root.get("players").isJsonObject()) {
                for (var en : root.getAsJsonObject("players").entrySet()) {
                    try {
                        JsonObject o = en.getValue().getAsJsonObject();
                        Entry e = new Entry();
                        e.displayUntil = o.has("displayUntil") ? o.get("displayUntil").getAsLong() : 0L;
                        e.cooldownUntil = o.has("cooldownUntil") ? o.get("cooldownUntil").getAsLong() : 0L;
                        PLAYERS.put(en.getKey(), e);
                    } catch (Exception ignored) {
                        // 单条脏数据跳过，其余照常
                    }
                }
            }
        } catch (Exception e) {
            NpcAiMod.LOGGER.error("[展示柜] 展示/冷却规则读取失败（本次会话按空处理，文件保留）", e);
        }
    }

    private static void save() {
        try {
            long now = System.currentTimeMillis();
            JsonObject players = new JsonObject();
            Iterator<Map.Entry<String, Entry>> it = PLAYERS.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, Entry> en = it.next();
                Entry e = en.getValue();
                // 剪枝：展示与冷却都结束超过 30 天的记录没有保留价值
                long staleBefore = now - 30L * 24L * 60L * 60L * 1000L;
                if (e.displayUntil < staleBefore && e.cooldownUntil < staleBefore) {
                    it.remove();
                    continue;
                }
                JsonObject o = new JsonObject();
                o.addProperty("displayUntil", e.displayUntil);
                o.addProperty("cooldownUntil", e.cooldownUntil);
                players.add(en.getKey(), o);
            }
            JsonObject root = new JsonObject();
            root.add("players", players);
            AtomicFiles.writeString(file(), GSON.toJson(root));
        } catch (Exception e) {
            NpcAiMod.LOGGER.error("[展示柜] 展示/冷却规则落盘失败", e);
        }
    }
}
