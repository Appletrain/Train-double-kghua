package com.kghua.npcai.service;

import com.kghua.npcai.NpcAiLog;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 上游「皮肤份数」桥（3.1.1，10-05）：按份出售的唯一反射口。
 *
 * <p>背景（用户反馈的最大事故）：上游皮肤是「拥有/不拥有」布尔，拥有重复份数只体现在
 * habitrain 存档的私有计数 {@code PlayerLotteryData.ownedSkinCounts} 里（键 {@code canonical(type)+"/"+skin}）。
 * 旧交易实现每卖一笔就整条 lock —— 拥有 5 份的玩家卖 1 份会失去整款。3.1.1 起交易按份走：
 * 成交只把卖家份数 -1，份数归零才真正 lock。
 *
 * <p><b>本类全反射 + 特性探测</b>：官方玩家 API（{@code com.habitrain.lottery.api.player}）不暴露份数，
 * 只能摸存储层 {@code com.habitrain.lottery.storage.PlayerLotteryStore}。已对真实 1.1.48 服 pack 版
 * javap 实核（2026-10-05）：
 * <ul>
 *   <li>{@code public static PlayerLotteryStore get()} —— 静态单例；</li>
 *   <li>{@code public PlayerLotteryData getOrLoad(UUID)} —— 读；</li>
 *   <li>{@code public boolean applyToPlayerWithRollback(UUID, Consumer)} —— <b>写正路</b>：
 *       copy→update→flush，flush 失败 restoreSnapshot 回滚并返回 false。
 *       作者自己的 {@code awardSkin(UUID,...)} 就是这一句（字节码实核），可视为官方写原语；</li>
 *   <li>{@code public static String normalizeEquippedSkin(String)} —— 皮肤名归一（份数键的第二段用它）；</li>
 *   <li>{@code SkinTypeKeys.canonical(String)} —— 类型归一（键的第一段）；</li>
 *   <li>构造语义（字节码实核）：unlock → putIfAbsent(键,1) 播种份数；lock 只删 unlocked 表、
 *       <b>不动份数</b>；normalize 裁掉 ≤0 的份数条目并给「已解锁但缺份数」的补 1。</li>
 * </ul>
 *
 * <p>降级：类/方法/字段任何一项缺失（1.1.6 等旧 habitrain）或初始化抛错 → {@link #available()}=false
 * 且<b>恰一次</b>告警，交易整体回退旧的「整行锁定」语义（TradeService 据此切换，见其 Plan/preflight）。
 * 运行期个别操作失败 → 该次返回保守值（count=-1 / add/set=false），不改 available，同分钟只告警一次。
 */
public final class SkinCopies {

    private static boolean initTried;
    private static boolean available;
    private static boolean warned;
    private static long lastOpWarnAt;

    private static Object store;            // PlayerLotteryStore.get()
    private static Method mGetOrLoad;       // getOrLoad(UUID) → PlayerLotteryData
    private static Method mApply;           // applyToPlayerWithRollback(UUID, Consumer) → boolean
    private static Method mIsLoadFailed;    // isLoadFailed(UUID) → boolean
    private static Method mCanonical;       // SkinTypeKeys.canonical(String) → String
    private static Method mNormalize;       // PlayerLotteryStore.normalizeEquippedSkin(String) → String
    private static Field fCounts;           // PlayerLotteryData.ownedSkinCounts : Map<String,Integer>

    private SkinCopies() {}

    /** 上游是否具备份数能力（初始化失败一次即永久 false；本次进程内不再重试） */
    public static synchronized boolean available() {
        init();
        return available;
    }

    /**
     * 玩家某皮肤的持有份数。
     * @return ≥0 = 份数（无记录 = 0）；-1 = 未知（初始化失败/读取异常/存档加载失败）——
     *         调用方遇到 -1 应按「本次操作回退旧语义」处理，绝不当 0 用
     */
    public static int count(UUID uuid, String canonicalType, String skin) {
        if (!available()) return -1;
        try {
            if (mIsLoadFailed != null && Boolean.TRUE.equals(mIsLoadFailed.invoke(store, uuid))) return -1;
            Object data = mGetOrLoad.invoke(store, uuid);
            if (data == null) return -1;
            Map<?, ?> counts = (Map<?, ?>) fCounts.get(data);
            if (counts == null) return 0;
            Object v = counts.get(key(canonicalType, skin));
            if (v instanceof Integer i) return Math.max(0, i);
            return 0;
        } catch (Throwable t) {
            opWarn("读取", t);
            return -1;
        }
    }

    /** 份数增量（带符号；结果钳到 ≥0）。true = 已落盘 */
    public static boolean add(UUID uuid, String canonicalType, String skin, int delta) {
        if (!available() || delta == 0) return false;
        try {
            String k = key(canonicalType, skin);
            return apply(uuid, data -> {
                Map<String, Integer> m = countsOf(data);
                Integer cur = m.get(k);
                m.put(k, Math.max(0, (cur == null ? 0 : cur) + delta));
            });
        } catch (Throwable t) {
            opWarn("增加", t);
            return false;
        }
    }

    /** 份数直接赋值（0 = 移除记录）。true = 已落盘 */
    public static boolean set(UUID uuid, String canonicalType, String skin, int value) {
        if (!available() || value < 0) return false;
        try {
            String k = key(canonicalType, skin);
            return apply(uuid, data -> {
                Map<String, Integer> m = countsOf(data);
                if (value == 0) m.remove(k);
                else m.put(k, value);
            });
        } catch (Throwable t) {
            opWarn("设置", t);
            return false;
        }
    }

    // ---------- 内部 ----------

    private static synchronized void init() {
        if (initTried) return;
        initTried = true;
        try {
            Class<?> storeCls = Class.forName("com.habitrain.lottery.storage.PlayerLotteryStore");
            Class<?> dataCls = Class.forName("com.habitrain.lottery.storage.PlayerLotteryData");
            Class<?> keysCls = Class.forName("com.habitrain.lottery.storage.SkinTypeKeys");
            store = storeCls.getMethod("get").invoke(null);
            mGetOrLoad = storeCls.getMethod("getOrLoad", UUID.class);
            mApply = storeCls.getMethod("applyToPlayerWithRollback", UUID.class, Consumer.class);
            mIsLoadFailed = storeCls.getMethod("isLoadFailed", UUID.class);
            mCanonical = keysCls.getMethod("canonical", String.class);
            mNormalize = storeCls.getMethod("normalizeEquippedSkin", String.class);
            fCounts = dataCls.getField("ownedSkinCounts");
            if (store == null) throw new IllegalStateException("PlayerLotteryStore.get() 返回 null");
            available = true;
        } catch (Throwable t) {
            available = false;
            warnOnce();
        }
    }

    /** 份数键：与上游一致 = canonical(type) + "/" + normalizeEquippedSkin(skin)（字节码实核 makeConcat 配方 `\u0001/\u0001`） */
    private static String key(String canonicalType, String skin) throws Exception {
        Object canonical = mCanonical.invoke(null, canonicalType);
        String norm = skin;
        if (mNormalize != null) {
            Object n = mNormalize.invoke(null, skin);
            if (n instanceof String s && !s.isBlank()) norm = s;
        }
        return (canonical == null ? canonicalType : canonical) + "/" + norm;
    }

    private static boolean apply(UUID uuid, Consumer<Object> fn) throws Exception {
        Object r = mApply.invoke(store, uuid, fn);
        return Boolean.TRUE.equals(r);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Integer> countsOf(Object data) {
        try {
            Map<String, Integer> m = (Map<String, Integer>) fCounts.get(data);
            if (m == null) {
                m = new HashMap<>();
                fCounts.set(data, m);
            }
            return m;
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("ownedSkinCounts 不可写", e);
        }
    }

    /** 初始化失败告警：恰一次（不影响功能——回退旧语义由调用方完成） */
    private static void warnOnce() {
        if (warned) return;
        warned = true;
        NpcAiLog.LOGGER.warn("[交易] 未接入上游皮肤份数（该 habitrain 版本不支持），回退整行锁定模式");
    }

    /** 运行期操作失败告警：同分钟最多一条（防刷屏；不改 available） */
    private static synchronized void opWarn(String what, Throwable t) {
        long now = System.currentTimeMillis();
        if (now - lastOpWarnAt < 60_000) return;
        lastOpWarnAt = now;
        NpcAiLog.LOGGER.warn("[交易] 皮肤份数{}失败（本次按旧语义/失败处理）", what, t);
    }
}
