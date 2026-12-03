package com.cowboymod.kcard;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 服务端持有缓存：UUID → 该玩家「持有中」的变体 key 集合（网站回包写入，见 {@link KcardWebHandler}）。
 *
 * <p><b>为什么要有这个</b>：召唤的唯一凭据是网站账本，但物品只能由服务端给——不能让客户端自报持有
 * （可伪造）。所以召唤时查这里（网站 kcard.holdings 回包的最新快照），未命中/过期 → 重查网站 + 挂起请求，
 * 网站回包后由 {@link KcardSummonService#onHoldings} 补发。物品是零价值纪念品（用户拍板定位），
 * 缓存只需 30 分钟 TTL 级别的最终一致，不做签名链路。
 *
 * <p>线程模型：handler 分发已在主线程；本类仍用 ConcurrentHashMap 防跨线程访问误用（如未来从其它入口调用）。
 */
public final class KcardOwnershipCache {
    private KcardOwnershipCache() {}

    private record CacheEntry(Set<String> keys, long atMs) {}

    /** 挂起动作类型（网站回包后按此分派；见 {@link KcardSummonService#onHoldings}）。 */
    public static final int ACTION_SUMMON = 0;
    public static final int ACTION_WEAR = 1;

    private record PendingEntry(String variantKey, int action, int slot, long atMs) {}

    /** 取出的挂起请求（slot 仅 ACTION_WEAR 有意义）。 */
    public record Pending(String variantKey, int action, int slot) {}

    /** 持有快照有效期：30 分钟（过期重新查网站）。 */
    private static final long TTL_MS = 30 * 60 * 1000L;
    /** 挂起召唤有效期：30 秒（网站迟迟不回就作废，玩家可重试）。 */
    private static final long PENDING_TTL_MS = 30_000L;

    private static final Map<UUID, CacheEntry> CACHE = new ConcurrentHashMap<>();
    private static final Map<UUID, PendingEntry> PENDING = new ConcurrentHashMap<>();

    /** 网站回包写入：整份替换（网站账本是最新权威，不做增量合并）。 */
    public static void put(UUID playerId, Collection<String> variantKeys) {
        CACHE.put(playerId, new CacheEntry(Set.copyOf(variantKeys), System.currentTimeMillis()));
    }

    /** 快照是否在有效期内（false = 必须重查网站，不能凭缓存下结论）。 */
    public static boolean fresh(UUID playerId) {
        CacheEntry e = CACHE.get(playerId);
        return e != null && System.currentTimeMillis() - e.atMs() < TTL_MS;
    }

    /** 缓存是否声称持有某变体（调用方必须先确认 {@link #fresh}）。 */
    public static boolean owns(UUID playerId, String variantKey) {
        CacheEntry e = CACHE.get(playerId);
        return e != null && e.keys().contains(variantKey);
    }

    /** 挂起一次召唤：缓存过期时先记下要召唤的变体，网站回包核对通过后补发。 */
    public static void setPending(UUID playerId, String variantKey) {
        PENDING.put(playerId, new PendingEntry(variantKey, ACTION_SUMMON, -1, System.currentTimeMillis()));
    }

    /** 挂起一次佩戴（与召唤共用同一挂起位——单卡槽语义下天然互斥，后到者覆盖前者）。 */
    public static void setPendingWear(UUID playerId, String variantKey, int slot) {
        PENDING.put(playerId, new PendingEntry(variantKey, ACTION_WEAR, slot, System.currentTimeMillis()));
    }

    /** 取出挂起请求（无论结果都移除；过期返回 null = 作废，玩家可重试）。 */
    public static Pending takePending(UUID playerId) {
        PendingEntry p = PENDING.remove(playerId);
        if (p == null) return null;
        if (System.currentTimeMillis() - p.atMs() > PENDING_TTL_MS) return null;
        return new Pending(p.variantKey(), p.action(), p.slot());
    }

    public static void clearPending(UUID playerId) {
        PENDING.remove(playerId);
    }
}
