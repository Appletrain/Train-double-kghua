package com.cowboymod.knife;

import com.cowboymod.crate.FollowRefCratePool;

/**
 * 让一一刃（刀皮）在开箱里**跟随「事件视界」**（3.4.78，用户 2026-11-04 口径：
 * 「刀皮不能通过好感度解锁，而是作为一个红皮只能被箱子抽出」）。
 *
 * <p>规则与玥饼手雷完全一致（同一个引擎 {@link FollowRefCratePool}）：
 * <ul>
 *   <li>皮肤条目 {@code knife/yiyi_blade}（品质 RED，2026-11-04 用户口径）；</li>
 *   <li>参考皮肤 {@code grenade/black_hole}（事件视界）—— 哪个箱子有视界就补进哪个；</li>
 *   <li>权重默认与视界一致，可用 {@code config/western_cowboy-cratepool-yiyi_blade.json} 的
 *       {@code weight} 覆盖；</li>
 *   <li>独立配置文件，{@code applied} 与玥饼那条互不影响（玥饼早已 applied=true，
 *       若共用一份配置，这条规则会被一起跳过）。</li>
 * </ul>
 *
 * <p>「只能被箱子抽出」在本 mod 里的落地方式：不登记到网站的主播皮肤表（{@code streamer_skins}）、
 * 不进任何商店/好感度解锁路径，只把 {@code knife/yiyi_blade} 写进箱子的 {@code skinWeights}。
 * 玩家之间自行交易不在本规则的约束范围内（与所有开箱皮肤一致）。
 */
public final class YiyiBladeCratePool {

    /** 皮肤条目写法：上游 {@code skinWeights} 用斜杠（{@code type/id}），不是冒号。 */
    public static final String SKIN_KEY = YiyiBlade.ENTRY;

    /** 跟随对象：事件视界（与玥饼同一条规则）。 */
    public static final String REFERENCE_KEY = "grenade/black_hole";

    /** 独立配置文件：不共享玥饼的 applied 状态。 */
    public static final String CONFIG_FILE = "western_cowboy-cratepool-yiyi_blade.json";

    private static final FollowRefCratePool POOL = new FollowRefCratePool(
            "yiyi_blade", "一一刃", SKIN_KEY, REFERENCE_KEY, CONFIG_FILE, YiyiBlade::isAvailable);

    private YiyiBladeCratePool() {}

    /** 在 {@link YiyiBlade#register()} 里调用一次（皮肤注册成功之后）。 */
    public static void register() {
        POOL.register();
    }

    /**
     * 扫描全部箱子，把一一刃补进「有事件视界」的那些（幂等：键已存在就不动）。
     *
     * @param force 手动命令用：忽略配置里的 {@code applied}，强制重新扫描
     */
    public static FollowRefCratePool.Result ensure(boolean force) {
        return POOL.ensure(force);
    }

    /** {@code /cowboy cratepool}：只读，逐箱报告视界与一一刃的权重。 */
    public static String describe() {
        return POOL.describe();
    }
}
