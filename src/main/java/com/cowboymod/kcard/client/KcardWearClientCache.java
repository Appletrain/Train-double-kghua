package com.cowboymod.kcard.client;

import com.cowboymod.kcard.KcardVariant;
import com.cowboymod.kcard.network.KcardWearSyncS2C;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 全服佩戴 K 卡缓存（客户端；10-24 身份跟随修复）。
 *
 * <p>数据源 = {@link KcardWearSyncS2C}：进服全量快照 + 佩戴变化增量 + 离线删除。
 * 只缓存「正在佩戴」的玩家；查不到 = 没戴/未知（两者渲染结果相同：不画卡）。
 *
 * <p>为什么要全局缓存而不是直接读实体组件：显示身份（变形者 disguise / JEB_ 打乱 /
 * 分裂人格等）指向的玩家可能不在客户端实体列表里，读不到其 CCA 组件。
 * 与 SRE 帽子系统的 {@code ClientHatEquipmentCache} 同款结构。
 */
public final class KcardWearClientCache {
    private KcardWearClientCache() {}

    /** 缓存值：变体 + 槽位（槽位语义同 {@code KcardWearComponent}）。 */
    public record Wear(KcardVariant variant, byte slot) {}

    private static final Map<UUID, Wear> WEAR = new ConcurrentHashMap<>();

    /** 收包应用：fullSync 先清空；variant=null 的条目删除（取下/离线）。 */
    public static void apply(KcardWearSyncS2C payload) {
        if (payload.fullSync()) WEAR.clear();
        for (KcardWearSyncS2C.Entry e : payload.entries()) {
            if (e.variant() == null) {
                WEAR.remove(e.player());
            } else {
                WEAR.put(e.player(), new Wear(e.variant(), e.slot()));
            }
        }
    }

    @Nullable
    public static Wear get(UUID player) {
        return player == null ? null : WEAR.get(player);
    }

    /** 断线清空：防止跨服务器/重连残留上一局的佩戴。 */
    public static void clear() {
        WEAR.clear();
    }
}
