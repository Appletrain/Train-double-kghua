package com.kghua.npcai.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.habitrain.lottery.api.skin.SkinQuality;
import com.habitrain.lottery.crate.CrateOutputQuota;
import com.habitrain.lottery.crate.CrateService;

import java.lang.reflect.Field;
import java.util.Map;

/**
 * 开箱「品质产出配额」的读取桥。
 *
 * 为什么需要反射：{@code CrateOutputQuota.progress(State, crateId, quality, limit)} 是公开的，
 * 但它要的 {@code CrateService$State} 挂在 {@code CrateService} 的 **private static** 字段 {@code state} 上，
 * 而 {@code CrateService} 的公开面只有 {@code inventory(UUID) / open(...) / catalogJson() / configJson()}，
 * 没有任何 State 访问器。{@code State} 自己的字段全 public，所以只差「拿到那个引用」这一步。
 *
 * 合规性：本 mod 走 Fabric 类加载器、habitrain_lottery 在无名模块里，对 public 类 + private 字段
 * 做 {@code setAccessible(true)} 是合法的（不是跨模块封装的破坏）。
 *
 * 降级：拿不到/读失败 → {@link #supported()} 永久为 false，配额字段整体省略，
 * 网站显示「上限以游戏内为准」而不是报错。反射结果是静态缓存的，失败不刷屏。
 */
public final class CrateQuotaBridge {

    /** CrateService.state；null = 不可用（永久降级） */
    private static final Field STATE = resolveState();

    private CrateQuotaBridge() {}

    private static Field resolveState() {
        try {
            Field f = CrateService.class.getDeclaredField("state");
            f.setAccessible(true);
            return f;
        } catch (Throwable t) {
            return null;
        }
    }

    public static boolean supported() {
        return STATE != null;
    }

    /** 当前存档状态；不可用/未启动 → null */
    private static CrateService.State state() {
        if (STATE == null) return null;
        try {
            Object v = STATE.get(null);
            return v instanceof CrateService.State s ? s : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 某箱子的品质配额：`[{quality, period, limit, produced, reserved, used, remaining, percent, allows}]`；不可用时空数组 */
    public static JsonArray quotaOf(String crateId) {
        JsonArray out = new JsonArray();
        CrateService.State s = state();
        if (s == null || crateId == null) return out;
        CrateService.CratePool pool = pool(s, crateId);
        if (pool == null || pool.outputLimits == null) return out;

        for (Map.Entry<String, CrateOutputQuota.Limit> e : pool.outputLimits.entrySet()) {
            if (e.getKey() == null || e.getValue() == null) continue;
            SkinQuality q = SkinQuality.fromId(e.getKey());
            if (q == null) continue; // 未知品质 id（配置手写）→ 跳过而不是崩
            try {
                CrateOutputQuota.Limit lim = CrateOutputQuota.limit(pool, q);
                if (lim == null || lim.limit <= 0) continue; // 0/负数 = 该品质未设上限，不予展示
                CrateOutputQuota.Progress p = CrateOutputQuota.progress(s, crateId, q, lim);
                if (p == null) continue;
                JsonObject o = new JsonObject();
                o.addProperty("quality", q.id());
                o.addProperty("qualityColor", q.color());
                o.addProperty("period", lim.period == null ? "" : lim.period);
                o.addProperty("limit", p.limit());
                o.addProperty("produced", p.produced());
                o.addProperty("reserved", p.reserved());
                o.addProperty("used", p.used());
                o.addProperty("remaining", p.remaining());
                o.addProperty("percent", p.percent());
                // allows(n, m) = max(0,n)+m <= remaining（「本局已产出 n 个后，再产 m 个放不放得下」）。
                // 「还能不能再产出 1 个」= allows(0, 1) ⇔ remaining ≥ 1。原写成 allows(1,1) 要求剩余 ≥2，
                // limit=1 的配额（木纹箱红周限 1）恒 false —— 网站曾据此假报「已用完」，别再改回去。
                o.addProperty("allows", p.allows(0, 1));
                out.add(o);
            } catch (Throwable t) {
                // 单个品质失败不影响其余：跳出该品质继续
            }
        }
        return out;
    }

    /**
     * 箱子运行时配置（管理端 configJson 落盘的权威值，比 {@code CrateCatalog.Entry} 更贴近现场）：
     * `{available, enabled, archived, name, description, rewardMode, skinDrawCount, rollCount,
     * minimumSkinCount, allowSameSkinInOneOpen, duplicateProtection, customPool}`。
     * 不可用（反射失败/箱子不存在）时 {@code available=false}，其余字段缺省。
     *
     * 名字与描述优先取管理端配的中文（{@code CratePool.name/description}），它们才是玩家在游戏内
     * 看到的文本；{@code CrateCatalog.Entry.nameKey} 只是个可能没有对应条目的翻译键。
     */
    public static JsonObject poolInfo(String crateId) {
        JsonObject out = new JsonObject();
        out.addProperty("available", false);
        CrateService.State s = state();
        if (s == null || crateId == null) return out;
        CrateService.CratePool p = pool(s, crateId);
        if (p == null) return out;
        out.addProperty("available", true);
        out.addProperty("enabled", p.enabled);
        out.addProperty("archived", p.archived);
        out.addProperty("name", p.name == null ? "" : p.name);
        out.addProperty("description", p.description == null ? "" : p.description);
        out.addProperty("rewardMode", p.rewardMode == null ? "" : p.rewardMode);
        out.addProperty("skinDrawCount", p.skinDrawCount);
        out.addProperty("rollCount", p.rollCount);
        out.addProperty("minimumSkinCount", p.minimumSkinCount);
        out.addProperty("allowSameSkinInOneOpen", p.allowSameSkinInOneOpen);
        out.addProperty("duplicateProtection", p.duplicateProtection);
        out.addProperty("customPool", p.customPool);
        return out;
    }

    /**
     * 箱子奖池的额外奖励（绿苹果/阵营卡/箱/钥匙等，{@code CratePool.extraRewards}）：
     * `[{type, cardKind, amount, chance, weight, maxPerOpen}]`。这是「打开这个箱子还可能出什么」的权威来源。
     */
    public static JsonArray extraRewards(String crateId) {
        JsonArray out = new JsonArray();
        CrateService.State s = state();
        if (s == null || crateId == null) return out;
        CrateService.CratePool pool = pool(s, crateId);
        if (pool == null || pool.extraRewards == null) return out;
        for (CrateService.ExtraReward er : pool.extraRewards) {
            if (er == null) continue;
            JsonObject o = new JsonObject();
            o.addProperty("type", er.type == null ? "" : er.type);
            o.addProperty("cardKind", er.cardKind == null ? "" : er.cardKind);
            o.addProperty("amount", er.amount);
            o.addProperty("chance", er.chance);
            o.addProperty("weight", er.weight);
            o.addProperty("maxPerOpen", er.maxPerOpen);
            out.add(o);
        }
        return out;
    }

    /** 箱子池：crates 优先，回落 pools（两者在 normalizeState 后同源，取先命中的） */
    private static CrateService.CratePool pool(CrateService.State s, String crateId) {
        CrateService.CratePool p = s.crates == null ? null : s.crates.get(crateId);
        if (p == null && s.pools != null) {
            p = s.pools.get(crateId);
        }
        return p;
    }
}
