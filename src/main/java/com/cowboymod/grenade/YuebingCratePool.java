package com.cowboymod.grenade;

import com.cowboymod.crate.FollowRefCratePool;

/**
 * 让玥饼手雷在开箱里**跟随「事件视界」**（3.4.64，用户 2026-10-31 口径：
 * 「有箱子中有视界，那么就有玥饼」）。
 *
 * <p>3.4.78 起具体扫描/写池逻辑抽到通用引擎 {@link FollowRefCratePool}（一一刃要挂同一条规则），
 * 本类只保留玥饼自己的参数：
 * <ul>
 *   <li>皮肤条目 {@code grenade/yuebing}；</li>
 *   <li>参考皮肤 {@code grenade/black_hole}（事件视界）；</li>
 *   <li>配置文件沿用原来的 {@code config/western_cowboy-cratepool.json}（{@code applied} 状态不变，
 *       老存档升级后不会重扫）；</li>
 *   <li>权重默认跟随参考皮肤，可用配置里的 {@code weight} 覆盖。</li>
 * </ul>
 *
 * <p>规则细节（只补不删、只做一次、时序坑）见 {@link FollowRefCratePool} 的类注释。
 */
public final class YuebingCratePool {

    /** 皮肤条目写法：上游 {@code skinWeights} 用斜杠（{@code type/id}），不是冒号。 */
    public static final String SKIN_KEY = YuebingGrenade.ENTRY;

    /** 跟随对象：事件视界（habitrain_skins 的 3D 黑洞手雷皮肤，RED）。 */
    public static final String REFERENCE_KEY = "grenade/black_hole";

    /** 配置文件（沿用 3.4.64 起的名字：老存档里的 applied=true 继续生效）。 */
    public static final String CONFIG_FILE = "western_cowboy-cratepool.json";

    private static final FollowRefCratePool POOL = new FollowRefCratePool(
            "yuebing", "玥饼", SKIN_KEY, REFERENCE_KEY, CONFIG_FILE, YuebingGrenade::isAvailable);

    private YuebingCratePool() {}

    /** 在 {@link YuebingGrenade#register()} 里调用一次（皮肤注册成功之后）。 */
    public static void register() {
        POOL.register();
    }

    /**
     * 扫描全部箱子，把玥饼补进「有事件视界」的那些（幂等：键已存在就不动）。
     *
     * @param force 手动命令用：忽略配置里的 {@code applied}，强制重新扫描
     */
    public static FollowRefCratePool.Result ensure(boolean force) {
        return POOL.ensure(force);
    }

    /** {@code /cowboy cratepool}：只读，逐箱报告视界与玥饼的权重。 */
    public static String describe() {
        return POOL.describe();
    }
}
