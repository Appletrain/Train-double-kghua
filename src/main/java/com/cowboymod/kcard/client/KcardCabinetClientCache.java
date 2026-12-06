package com.cowboymod.kcard.client;

import com.cowboymod.kcard.network.KcardCabinetStateS2C;
import org.jetbrains.annotations.Nullable;

/**
 * 客户端展示柜快照缓存（10-06）：网站权威 state 的最近一份，供浏览界面「展示柜」页签读取。
 *
 * <p>为什么要缓存而不是只靠事件：state S2C 可能比界面打开先到（holdings 开屏与 state
 * 是两条包，网络重排不保证顺序）——界面 init 时读缓存即可拿到最新快照；界面开着时
 * {@code KcardClientNet} 会直接转发给界面原地刷新。切服务器/重连由新 state 覆盖，
 * 匹配用 {@code pos}（同一位置才有意义）。
 */
public final class KcardCabinetClientCache {

    private static volatile KcardCabinetStateS2C latest;

    private KcardCabinetClientCache() {}

    public static void put(KcardCabinetStateS2C state) {
        latest = state;
    }

    /** 指定柜子的最新快照（无 = null）。 */
    @Nullable
    public static KcardCabinetStateS2C get(long pos) {
        KcardCabinetStateS2C s = latest;
        return (s != null && s.pos() == pos) ? s : null;
    }

    public static void clear() {
        latest = null;
    }
}
