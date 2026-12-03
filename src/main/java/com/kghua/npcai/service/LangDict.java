package com.kghua.npcai.service;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kghua.npcai.NpcAiMod;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

import java.io.Reader;
import java.util.HashMap;
import java.util.Map;

/**
 * 服务端中文词典（3.0.0 / 09-29 新建）：把**所有已安装内容包**的中文语言文件合并成一张表，
 * 供网站侧把皮肤 / 箱子 / 品质 / 类型解析成中文名。
 *
 * 为什么不能沿用 {@link com.kghua.npcai.data.ZhLangResolver}：那个类在 static 块里写死了几条
 * classpath 路径（SRE / noellesroles / western_cowboy），而换血后的名字分散在**运行时才知道存在**的
 * 内容包里——pifu 把皮肤名放在 `assets/pifu/lang/` 却注册成 `starrailexpress` 命名空间的皮肤，
 * habitrain_skins 又用自己的命名空间。写死路径必然漏。所以这里改成扫
 * {@link ResourceManager#listResources}：凡是 `assets/*&#47;lang/zh_cn.json` 一律读进来。
 * 这样以后再加内容包，网站的名字自动就有，本类一行都不用改。
 *
 * 缓存按 {@link ResourceManager} 实例区分：/reload 后资源管理器换了新实例，下次查表自动重建
 * （否则改了语言文件要重启服务器才生效）。
 *
 * 全部查表失败都回退 null / 原值，绝不抛异常——名字只是展示层，不该把整页请求打死。
 */
public final class LangDict {

    /** 已加载词典对应的资源管理器；换实例（/reload）即失效重建 */
    private static ResourceManager loadedFor;
    private static Map<String, String> dict = Map.of();

    private LangDict() {}

    private static void ensure(MinecraftServer server) {
        if (server == null) return;
        ResourceManager rm;
        try {
            rm = server.getResourceManager();
        } catch (Throwable t) {
            return;
        }
        if (rm == null || rm == loadedFor) return;
        synchronized (LangDict.class) {
            if (rm == loadedFor) return;
            Map<String, String> fresh = new HashMap<>(4096);
            int files = 0;
            try {
                Map<ResourceLocation, Resource> found = rm.listResources("lang",
                    rl -> rl.getPath().endsWith("/zh_cn.json"));
                for (Map.Entry<ResourceLocation, Resource> e : found.entrySet()) {
                    try (Reader in = e.getValue().openAsReader()) {
                        JsonElement el = JsonParser.parseReader(in);
                        if (el == null || !el.isJsonObject()) continue;
                        JsonObject obj = el.getAsJsonObject();
                        // 后读到的覆盖先读到的：同名键以靠后的包为准（与客户端资源包优先级同向）
                        for (Map.Entry<String, JsonElement> kv : obj.entrySet()) {
                            if (kv.getValue() != null && kv.getValue().isJsonPrimitive()) {
                                fresh.put(kv.getKey(), kv.getValue().getAsString());
                            }
                        }
                        files++;
                    } catch (Throwable t) {
                        // 单个语言文件坏掉不影响其余
                    }
                }
            } catch (Throwable t) {
                NpcAiMod.LOGGER.warn("[lang-dict] 扫描语言文件失败，中文名将回退原值: {}", t.toString());
            }
            dict = fresh;
            loadedFor = rm;
            NpcAiMod.LOGGER.info("[lang-dict] 服务端中文词典就绪：{} 个语言文件，{} 条", files, fresh.size());
        }
    }

    /** 精确查表；未加载或没有该键 → null */
    public static String get(MinecraftServer server, String key) {
        if (key == null || key.isBlank()) return null;
        ensure(server);
        return dict.get(key);
    }

    /** 第一个命中的键值；全不命中 → null */
    public static String first(MinecraftServer server, String... keys) {
        ensure(server);
        for (String k : keys) {
            if (k == null || k.isBlank()) continue;
            String v = dict.get(k);
            if (v != null && !v.isBlank()) return v;
        }
        return null;
    }

    // ---------- 具体查表（键格式来自内容包实测，见 jarcheck） ----------

    /**
     * 皮肤中文名。键规范是 {@code screen.sre.skins.<type>.<id>.name}（pifu / habitrain_skins / hats
     * 三个内容包都遵守），类型用**规范名**（revolver 而非 gun）——先按传入值查，再按 wire→canonical 换一次。
     */
    public static String skinName(MinecraftServer server, String type, String id) {
        if (id == null || id.isBlank()) return null;
        ensure(server);
        String t = canonical(type);
        String v = first(server, "screen.sre.skins." + t + "." + id + ".name",
            "screen.sre.skins." + type + "." + id + ".name");
        return v != null ? v : id; // 查不到就用 id 顶着（网站本来也这么显示）
    }

    /** 皮肤中文描述（键后缀 .desc）；没有 → null */
    public static String skinDesc(MinecraftServer server, String type, String id) {
        if (id == null || id.isBlank()) return null;
        ensure(server);
        String t = canonical(type);
        return first(server, "screen.sre.skins." + t + "." + id + ".desc",
            "screen.sre.skins." + type + "." + id + ".desc");
    }

    /** 类型中文标签（刀 / 手枪 / 球棒 / 手雷 / 帽子）；没有 → 原值 */
    public static String typeLabel(MinecraftServer server, String type) {
        String t = canonical(type);
        String v = get(server, "skin.habitrain_lottery.type." + t);
        return v != null ? v : t;
    }

    /** 品质中文标签（白 / 蓝 / 紫 / 金 / 红）；没有 → 原值 */
    public static String qualityLabel(MinecraftServer server, String qualityId) {
        if (qualityId == null || qualityId.isBlank()) return "";
        String v = get(server, "skin.habitrain_lottery.quality." + qualityId);
        return v != null ? v : qualityId;
    }

    /**
     * 箱子中文名。上游的 {@code CrateCatalog.Entry.nameKey()} 形如
     * {@code screen.habitrain_lottery.crate.<id>}，但语言文件里只提供 {@code .hint / .key_hint}，
     * 名称多半由管理端在 configJson 里写死（{@code CratePool.name}，本来就是中文）——
     * 所以调用方要先把管理端配的名字传进 configured，本方法只做兜底查表。
     */
    public static String crateName(MinecraftServer server, String configured, String nameKey, String crateId) {
        if (configured != null && !configured.isBlank()) return configured;
        ensure(server);
        String v = first(server, nameKey, nameKey == null ? null : nameKey + ".name",
            "screen.habitrain_lottery.crate." + crateId);
        return v != null ? v : (crateId == null ? "" : crateId);
    }

    /** 箱子描述：管理端配置优先，其次 {@code <nameKey>.hint}（如「紫晶箱，主要抽取紫色品质皮肤。」） */
    public static String crateDesc(MinecraftServer server, String configured, String nameKey, String crateId) {
        if (configured != null && !configured.isBlank()) return configured;
        ensure(server);
        String v = first(server, nameKey == null ? null : nameKey + ".hint",
            "screen.habitrain_lottery.crate." + crateId + ".hint");
        return v != null ? v : "";
    }

    /** 钥匙名：{@code screen.habitrain_lottery.crate.key.<crateId>}（如「紫晶钥匙」） */
    public static String keyName(MinecraftServer server, String configured, String crateId) {
        if (configured != null && !configured.isBlank()) return configured;
        String v = get(server, "screen.habitrain_lottery.crate.key." + crateId);
        return v != null ? v : (crateId == null ? "" : crateId);
    }

    /** 开箱结果消息：上游 {@code OpenResult.message()} 返回的是翻译键（crates.opened 等），不是中文 */
    public static String crateMessage(MinecraftServer server, String messageKeyOrText) {
        if (messageKeyOrText == null || messageKeyOrText.isBlank()) return "";
        String v = get(server, messageKeyOrText);
        return v != null ? v : messageKeyOrText;
    }

    /** wire 类型 → 规范类型（gun → revolver；与上游 SkinTypeKeys.canonical 同规则） */
    public static String canonical(String type) {
        if (type == null || type.isBlank()) return "";
        String t = type.trim().toLowerCase(java.util.Locale.ROOT);
        int colon = t.indexOf(':');
        if (colon >= 0 && colon < t.length() - 1) {
            t = t.substring(colon + 1);
        }
        return "gun".equals(t) ? "revolver" : t;
    }

    /** 规范类型 → wire 类型（revolver → gun；网站图标文件名与既有 300+ 张贴图都用 gun） */
    public static String wire(String canonical) {
        return "revolver".equals(canonical) ? "gun" : canonical;
    }
}
