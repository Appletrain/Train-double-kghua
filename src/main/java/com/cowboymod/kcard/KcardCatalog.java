package com.cowboymod.kcard;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kghua.npcai.NpcAiMod;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * 卡名/烫色/卡背中文标签表，读 jar 内 {@code assets/western_cowboy/kcard_catalog.json}。
 * 该文件由 {@code tools/make_kcard_textures.py} 从网站 kcards.js 生成（绝不手写第二份表）。
 * 未知 slug 一律降级用 slug 原文显示——网站将来加卡时旧 mod 不崩。
 */
public final class KcardCatalog {
    private KcardCatalog() {}

    /** 专属炫彩配色（card-config 的 exclusive 条目；仅真有内容的卡非 null，字段可缺省）。
     *  accent（10-10 批次九）= 预计算提亮色（生成端与网站 viewer exclusiveAccentColor
     *  逐位同式），仅特效徽标着色用；缺省 → 渲染层回退 #c9a24a（同网站无配色回退）。 */
    public record Exclusive(String color, String color2, String[] edge, String[] rim, String accent) {}

    public record CardInfo(String slug, String title, String english, int num, String gen, boolean rare,
                           boolean fx, Exclusive exclusive) {}

    private static Map<String, CardInfo> cards;
    private static Map<String, String> finishes;
    private static Map<String, String> backs;
    private static Map<String, String> fxLabels = new HashMap<>(Map.of("star", "星芒", "dot", "光点"));
    private static String levelLabel = "传说";

    public static synchronized void ensureLoaded() {
        if (cards != null) return;
        Map<String, CardInfo> c = new HashMap<>();
        Map<String, String> f = new HashMap<>();
        Map<String, String> b = new HashMap<>();
        Map<String, String> fxb = new HashMap<>(fxLabels); // 默认兜底；catalog 有 fxLabels 块则覆盖
        try (InputStream in = KcardCatalog.class.getResourceAsStream("/assets/western_cowboy/kcard_catalog.json")) {
            if (in == null) throw new IllegalStateException("kcard_catalog.json 不在 jar 里（构建遗漏？）");
            JsonObject root = JsonParser.parseReader(
                new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
            levelLabel = root.has("levelLabel") ? root.get("levelLabel").getAsString() : levelLabel;
            for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("finishes").entrySet()) {
                f.put(e.getKey(), e.getValue().getAsString());
            }
            for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("backs").entrySet()) {
                b.put(e.getKey(), e.getValue().getAsString());
            }
            if (root.has("fxLabels") && root.get("fxLabels").isJsonObject()) {
                for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("fxLabels").entrySet()) {
                    fxb.put(e.getKey(), e.getValue().getAsString());
                }
            }
            JsonArray arr = root.getAsJsonArray("cards");
            for (JsonElement el : arr) {
                JsonObject o = el.getAsJsonObject();
                CardInfo info = new CardInfo(
                    o.get("slug").getAsString(),
                    o.get("title").getAsString(),
                    o.has("english") ? o.get("english").getAsString() : "",
                    o.has("num") ? o.get("num").getAsInt() : 0,
                    o.has("gen") ? o.get("gen").getAsString() : "",
                    o.has("rare") && o.get("rare").getAsBoolean(),
                    !o.has("fx") || o.get("fx").getAsBoolean(),   // 旧 catalog 无 fx 字段 → 视为有（向前兼容）
                    parseExclusive(o));
                c.put(info.slug(), info);
            }
        } catch (Exception ex) {
            NpcAiMod.LOGGER.warn("[kcard] catalog 加载失败（卡名将退化为 slug 原文）: {}", ex.toString());
        }
        cards = c;
        finishes = f;
        backs = b;
        fxLabels = fxb;
    }

    /** 解析 exclusive 配色块；无内容（color 与 edge 全缺）→ null（渲染层按网站 uniform 初值装配）。 */
    private static Exclusive parseExclusive(JsonObject o) {
        if (!o.has("exclusive") || !o.get("exclusive").isJsonObject()) return null;
        JsonObject e = o.getAsJsonObject("exclusive");
        String color = strOrNull(e, "color");
        String color2 = strOrNull(e, "color2");
        String[] edge = strArray(e, "edge");
        String[] rim = strArray(e, "rim");
        if (color == null && edge == null) return null;
        return new Exclusive(color, color2, edge, rim, strOrNull(e, "accent"));
    }

    private static String strOrNull(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : null;
    }

    private static String[] strArray(JsonObject o, String key) {
        if (!o.has(key) || !o.get(key).isJsonArray()) return null;
        JsonArray a = o.getAsJsonArray(key);
        if (a.isEmpty()) return null;
        String[] out = new String[a.size()];
        for (int i = 0; i < a.size(); i++) {
            out[i] = a.get(i).getAsString();
        }
        return out;
    }

    public static String levelLabel() {
        ensureLoaded();
        return levelLabel;
    }

    /** 卡名；未知 slug 返回 slug 原文。 */
    public static String title(String slug) {
        ensureLoaded();
        CardInfo i = cards.get(slug);
        return i != null ? i.title() : slug;
    }

    public static boolean known(String slug) {
        ensureLoaded();
        return cards.containsKey(slug);
    }

    /** 该卡是否带星野特效层（gen3「青苹果」素材无 effects 层 → false：渲染绝不套共用星野图）。 */
    public static boolean hasFx(String slug) {
        ensureLoaded();
        CardInfo i = cards.get(slug);
        return i != null && i.fx();
    }

    /** 专属炫彩配色；非炫彩卡 / 未知 slug / 无配色块 → null（渲染层按网站 uniform 初值装配）。 */
    public static Exclusive exclusive(String slug) {
        ensureLoaded();
        CardInfo i = cards.get(slug);
        return i != null ? i.exclusive() : null;
    }

    public static String finishLabel(String finish) {
        ensureLoaded();
        return finishes.getOrDefault(finish, finish);
    }

    public static String backLabel(String back) {
        ensureLoaded();
        return backs.getOrDefault(back, back);
    }

    /** 特效标签（星芒/光点）；无特效（null/空/none）返回空串——调用方据此「没有就不加」。 */
    public static String fxLabel(String fx) {
        if (fx == null || fx.isEmpty() || "none".equals(fx)) return "";
        ensureLoaded();
        return fxLabels.getOrDefault(fx, fx);
    }
}
