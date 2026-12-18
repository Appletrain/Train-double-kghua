package com.kghua.npcai.service;

import com.habitrain.lottery.api.bridge.LotteryOperations;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.habitrain.lottery.api.player.HabiCardApi;
import com.habitrain.lottery.api.player.HabiCardKind;
import com.habitrain.lottery.api.player.HabiSkinPlayerApi;
import com.habitrain.lottery.api.player.HabiSystemItemApi;
import com.habitrain.lottery.api.player.HabiTitleApi;
import com.habitrain.lottery.api.skin.SkinDefinition;
import com.habitrain.lottery.api.skin.SkinQuality;
import com.kghua.npcai.webbridge.OfflineUuid;
import net.minecraft.server.MinecraftServer;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 账户仓库（网站终端「仓库」页签）：warehouse.list。
 *
 * 3.0.0（09-29）新建。上游**没有**公开的仓库服务类——只有一条记录
 * {@code com.habitrain.lottery.warehouse.WarehouseEntry}，真正组装它的是客户端界面。
 * 所以这里按游戏内仓库的分区（见语言文件 {@code screen.habitrain_lottery.warehouse.category.*}：
 * 全部/外观/角色卡/箱子/道具）**自己拼**，但每一类的数据都取自作者公开 API，不是另立一份账本：
 *
 * | kind | 来源 | 中文名来源 |
 * | --- | --- | --- |
 * | `currency` | {@code HabiLotteryApi.getGreenApples} | `warehouse.green_apples` |
 * | `skin` | {@code HabiSkinPlayerApi.unlockedAll/equippedAll} | {@code screen.sre.skins.<t>.<id>.name} |
 * | `card` | {@code HabiCardApi.all} | {@code daily.card.<kind>} |
 * | `crate` | {@code CrateService.inventory} | 管理端配置 / {@code crate.<id>.hint} |
 * | `key` | {@code CrateService.inventory} | {@code crate.key.<crateId>} |
 * | `special` | {@code HabiSystemItemApi.balances + definition} | 作者注册的 name/description |
 * | `title` | {@code HabiTitleApi.owned + current} | 上游无公开目录访问器 → 用 id |
 *
 * kind 字符串（`card/crate/currency/key/role/special/title`）直接取自语言文件的
 * {@code warehouse.kind.*} 命名，与游戏内同一套词汇——网站按 kind 分组时不必再翻译一遍。
 *
 * 全部只读，离线可读（皮肤/卡/箱子/系统道具都存在世界落盘里）；只有 `currentTitle` 之类
 * 依赖在线状态的部分会缺省。
 */
public final class WarehouseService {

    private WarehouseService() {}

    /**
     * 仓库清单：`{items:[{kind,id,type?,name,description,count,color,quality,qualityLabel,equipped}],
     * categories:[{id,label}], greenApples}`
     *
     * `categories` 直接由 {@code warehouse.category.*} 生成（全部/外观/角色卡/箱子/道具），
     * 网站照着渲染页签即可，中文不再硬编码在第二处。
     */
    public static JsonObject list(MinecraftServer server, String gameId) {
        UUID uuid = OfflineUuid.of(gameId);
        JsonObject r = new JsonObject();
        JsonArray items = new JsonArray();
        r.add("items", items);

        int apples = HabiAssets.greenApples(uuid);
        r.addProperty("greenApples", apples);
        r.add("categories", categories(server));

        // 货币：绿苹果永远占一行（余额为 0 也显示，玩家需要看到「我有多少」）
        JsonObject currency = new JsonObject();
        currency.addProperty("kind", "currency");
        currency.addProperty("id", "green_apples");
        currency.addProperty("name", text(server, "warehouse.green_apples", "绿苹果"));
        currency.addProperty("description", text(server, "warehouse.green_apples_hint", ""));
        currency.addProperty("count", apples);
        currency.addProperty("color", 0x7CBF3F);
        currency.addProperty("equipped", false);
        items.add(currency);

        skins(server, uuid, items);
        cards(server, uuid, items);
        var inventory = CrateInventory.read(uuid);
        r.addProperty("crateInventoryReady", inventory.isPresent());
        inventory.ifPresent(inv -> cratesAndKeys(server, inv, items));
        specials(server, uuid, items);
        titles(server, uuid, items);
        return r;
    }

    // ---------- 各分区 ----------

    /** 外观：已解锁皮肤，装备中的带 equipped=true（网站按此显示「已装备」角标） */
    private static void skins(MinecraftServer server, UUID uuid, JsonArray items) {
        Map<String, List<String>> owned = safe(() -> HabiSkinPlayerApi.unlockedAll(uuid), Map.of());
        Map<String, String> equipped = safe(() -> HabiSkinPlayerApi.equippedAll(uuid), Map.of());
        for (Map.Entry<String, List<String>> e : owned.entrySet()) {
            String canonical = e.getKey();
            if (canonical == null || e.getValue() == null) continue;
            String type = LangDict.wire(canonical); // 对外一律 wire（gun），与网站图标/历史数据一致
            String worn = equipped.get(canonical);
            for (String id : e.getValue()) {
                if (id == null || id.isBlank()) continue;
                JsonObject o = new JsonObject();
                o.addProperty("kind", "skin");
                o.addProperty("id", type + "/" + id); // type/id：网站据此拼 {type}_{id}.png
                o.addProperty("type", type);
                o.addProperty("skinId", id);
                o.addProperty("name", LangDict.skinName(server, type, id));
                String desc = LangDict.skinDesc(server, type, id);
                if (desc != null && !desc.isBlank()) o.addProperty("description", desc);
                o.addProperty("count", 1);
                o.addProperty("equipped", id.equalsIgnoreCase(worn));
                SkinDefinition def = HabiAssets.skin(canonical, id).orElse(null);
                o.addProperty("color", def != null ? def.color() : -1);
                SkinQuality q = def != null ? def.quality() : null;
                o.addProperty("quality", q == null ? "" : q.id());
                o.addProperty("qualityLabel", q == null ? "" : LangDict.qualityLabel(server, q.id()));
                items.add(o);
            }
        }
    }

    /** 角色卡：阵营卡 4 类 + 自选卡 + 突破上限卡（名/描述取自 daily.card.*，与游戏内同源） */
    private static void cards(MinecraftServer server, UUID uuid, JsonArray items) {
        Map<String, Integer> all = safe(() -> HabiCardApi.all(uuid), Map.of());
        for (HabiCardKind kind : HabiCardKind.ordered()) {
            if (kind == null) continue;
            String id = kind.id();
            int count = all.getOrDefault(id, 0);
            JsonObject o = new JsonObject();
            o.addProperty("kind", "card");
            o.addProperty("id", id);
            o.addProperty("name", text(server, "screen.habitrain_lottery.daily.card." + id, id));
            o.addProperty("description",
                text(server, "screen.habitrain_lottery.daily.card." + id + ".desc",
                    text(server, "screen.habitrain_lottery.warehouse.card_hint." + id, "")));
            o.addProperty("count", count);
            o.addProperty("color", 0xD08A3A);
            o.addProperty("equipped", false);
            items.add(o);
        }
    }

    /** 箱子与钥匙：两类同出一个 inventory，各自按箱子目录配钥匙（名字取自 crate.key.<crateId>） */
    private static void cratesAndKeys(MinecraftServer server, Map<String, Integer> inv, JsonArray items) {
        List<LotteryOperations.Crate> entries = safe(() -> LotteryOperations.inventory().crates(), List.of());
        for (LotteryOperations.Crate entry : entries) {
            if (entry == null || entry.archived()) continue;
            String crateId = entry.id();
            if (crateId == null || crateId.isBlank()) continue;
            JsonObject pool = CrateQuotaBridge.poolInfo(crateId);

            int crateCount = countOf(inv, crateId, safeKey(() -> LotteryOperations.inventory().crateItemId(crateId)));
            JsonObject c = new JsonObject();
            c.addProperty("kind", "crate");
            c.addProperty("id", crateId);
            c.addProperty("name", LangDict.crateName(server, str(pool, "name"), entry.nameKey(), crateId));
            c.addProperty("description",
                LangDict.crateDesc(server, str(pool, "description"), entry.nameKey(), crateId));
            c.addProperty("count", crateCount);
            c.addProperty("color", entry.color());
            c.addProperty("equipped", false);
            items.add(c);

            String rawKey = entry.keyId();
            int keyCount = 0;
            keyCount += inv.getOrDefault(rawKey == null ? "" : rawKey, 0);
            String keyItem = safeKey(() -> LotteryOperations.inventory().keyItemId(crateId));
            keyCount += countOf(inv, crateId, keyItem);
            if (keyCount > 0) {
                JsonObject k = new JsonObject();
                k.addProperty("kind", "key");
                k.addProperty("id", rawKey == null || rawKey.isBlank() ? crateId : rawKey);
                k.addProperty("crateId", crateId);
                k.addProperty("name", LangDict.keyName(server, entry.keyName(), crateId));
                k.addProperty("description", text(server, entry.nameKey() == null ? null
                    : entry.nameKey() + ".key_hint", ""));
                k.addProperty("count", keyCount);
                k.addProperty("color", entry.color());
                k.addProperty("equipped", false);
                items.add(k);
            }
        }
    }

    /** 系统道具：作者注册的 Definition 自带中文 name/description/icon/color，原样透传 */
    private static void specials(MinecraftServer server, UUID uuid, JsonArray items) {
        Map<String, Integer> balances = safe(() -> HabiSystemItemApi.balances(uuid), Map.of());
        for (Map.Entry<String, Integer> e : balances.entrySet()) {
            String id = e.getKey();
            if (id == null || id.isBlank()) continue;
            int count = e.getValue() == null ? 0 : e.getValue();
            HabiSystemItemApi.Definition def = safe(() -> HabiSystemItemApi.definition(id), null);
            JsonObject o = new JsonObject();
            o.addProperty("kind", "special");
            o.addProperty("id", id);
            o.addProperty("name", def != null && def.name() != null && !def.name().isBlank()
                ? def.name() : id);
            o.addProperty("description", def != null && def.description() != null ? def.description() : "");
            o.addProperty("count", count);
            o.addProperty("color", def != null ? def.color() : 0x9E9E9E);
            o.addProperty("icon", def != null && def.icon() != null ? def.icon().toString() : "");
            o.addProperty("equipped", false);
            items.add(o);
        }
    }

    /**
     * 称号：上游只公开 {@code owned(uuid)/current(uuid)}，没有目录访问器
     * （{@code TitleCatalog} 是个被实例持有的普通类，没有静态 getter）→ 名字用 id 顶着。
     * 称号在网站上是次要分区，不值得为它去反射私有字段。
     */
    private static void titles(MinecraftServer server, UUID uuid, JsonArray items) {
        List<String> owned = safe(() -> HabiTitleApi.owned(uuid), List.of());
        String current = safe(() -> HabiTitleApi.current(uuid), null);
        for (String id : owned) {
            if (id == null || id.isBlank()) continue;
            JsonObject o = new JsonObject();
            o.addProperty("kind", "title");
            o.addProperty("id", id);
            o.addProperty("name", id);
            o.addProperty("description", "");
            o.addProperty("count", 1);
            o.addProperty("color", 0xC9A227);
            o.addProperty("equipped", id.equals(current));
            items.add(o);
        }
    }

    // ---------- 工具 ----------

    /** 分区页签：id 用语言文件的原词（all/appearance/cards/crates/items），label 取中文 */
    private static JsonArray categories(MinecraftServer server) {
        JsonArray arr = new JsonArray();
        for (String id : new String[] {"all", "appearance", "cards", "crates", "items"}) {
            JsonObject o = new JsonObject();
            o.addProperty("id", id);
            o.addProperty("label", text(server, "screen.habitrain_lottery.warehouse.category." + id, id));
            arr.add(o);
        }
        return arr;
    }

    /** 物品 id 的两种形态（`habitrain_lottery:key_x` 与 `key_x`）与裸 id 各试一次 */
    private static int countOf(Map<String, Integer> inv, String bareId, String itemId) {
        int n = inv.getOrDefault(bareId == null ? "" : bareId, 0);
        if (itemId != null && !itemId.isBlank()) {
            n += inv.getOrDefault(itemId, 0);
            int colon = itemId.indexOf(':');
            if (colon >= 0) {
                n += inv.getOrDefault(itemId.substring(colon + 1), 0);
            }
        }
        return n;
    }

    /** 语言文件查表；缺失 → 兜底值 */
    private static String text(MinecraftServer server, String key, String fallback) {
        if (key == null || key.isBlank()) return fallback == null ? "" : fallback;
        String v = LangDict.get(server, key);
        if (v != null && !v.isBlank()) return v;
        return fallback == null ? "" : fallback;
    }

    /** 十六进制颜色串（如 `#AABBCC` / `AABBCC`）→ int；解析不出给灰 */
    private static int parseColor(String hex) {
        if (hex == null || hex.isBlank()) return 0x9E9E9E;
        String s = hex.startsWith("#") ? hex.substring(1) : hex;
        try {
            return (int) (Long.parseLong(s, 16) & 0xFFFFFFL);
        } catch (Throwable t) {
            return 0x9E9E9E;
        }
    }

    private static String str(JsonObject o, String key) {
        try {
            return o != null && o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : "";
        } catch (Throwable t) {
            return "";
        }
    }

    private static String safeKey(ThrowingSupplier<String> s) {
        return safe(s, null);
    }

    /** 上游 API 出任何异常都按「该项没有」处理：仓库是展示页，不该被单个条目打崩 */
    private static <T> T safe(ThrowingSupplier<T> s, T fallback) {
        try {
            T v = s.get();
            return v == null ? fallback : v;
        } catch (Throwable t) {
            return fallback;
        }
    }

    @FunctionalInterface
    private interface ThrowingSupplier<T> {
        T get() throws Throwable;
    }
}
