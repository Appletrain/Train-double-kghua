package com.cowboymod.warden;

import io.wifi.starrailexpress.SREConfig;
import io.wifi.starrailexpress.api.SRERole;
import io.wifi.starrailexpress.game.GameConstants;
import io.wifi.starrailexpress.index.TMMItems;
import net.minecraft.resources.ResourceLocation;

/**
 * 监守者（Warden）全部数值常量。
 * 数值口径见 文档/监守者制作方案-2026-10-18.md §0.1（用户 2026-10-18 最终确认）。
 */
public final class WardenConstants {
    private WardenConstants() {}

    /**
     * 迷失杀手（lost_killer）：属于杀手阵营，但监守者必须把他当平民看待
     * （看不见、不共享队友黑暗豁免、深暗之域按平民处理）。用户 2026-12-15 口径。
     */
    public static boolean isLostKiller(SRERole role) {
        return role != null && role.identifier() != null
                && "lost_killer".equals(role.identifier().getPath());
    }

    public static final String MOD_ID = "western_cowboy";
    public static final ResourceLocation ROLE_ID = ResourceLocation.fromNamespaceAndPath(MOD_ID, "warden");

    public static final ResourceLocation SKILL_ECHO_ID = ResourceLocation.fromNamespaceAndPath(MOD_ID, "warden_deep_dark_echo");
    public static final ResourceLocation SKILL_SCREECH_ID = ResourceLocation.fromNamespaceAndPath(MOD_ID, "warden_sonic_screech");
    public static final ResourceLocation SKILL_RESONANCE_ID = ResourceLocation.fromNamespaceAndPath(MOD_ID, "warden_shriek_resonance");
    public static final ResourceLocation SKILL_SWITCH_ID = ResourceLocation.fromNamespaceAndPath(MOD_ID, "warden_switch_skill");

    /** 基础大范围听距（格）；也是监守者语音能听到的最大距离（用户 2026-10-19：15 → 20） */
    public static final double BASE_LARGE_RADIUS = 20.0D;
    /** 基础小范围听距（格）；也是监守者语音的满音量距离（3.4.43：6 → 10） */
    public static final double BASE_SMALL_RADIUS = 10.0D;
    /** 每购买一次耳朵：大范围 +10 格（用户 2026-10-21 口径：5 → 10） */
    public static final double EAR_LARGE_BONUS = 10.0D;
    /** 每购买一次耳朵：小范围 +5 格（3.4.43 用户口径：1 → 5） */
    public static final double EAR_SMALL_BONUS = 5.0D;

    /** 声音记忆：1s 内的声音算「当前声音来源」（愤怒/尖啸体声源统计窗口） */
    public static final int SOUND_MEMORY_TICKS = 20;
    /** 小范围轮廓：声音停止 3s 后消失（用户最终口径） */
    public static final int SMALL_OUTLINE_TICKS = 60;

    /**
     * 大范围圆圈生命周期（tick）：固定位置、无动画，出现 1s 后直接消失（3.4.24 用户口径）。
     * 为降低人多时的渲染开销，圆圈不再连续放大/淡出，只是原地一个小圆环。
     */
    public static final int RIPPLE_TICKS = 20;
    /**
     * 圆圈生成间隔（tick）：每 1s 一个（与生命周期相同）。
     * 持续发声时每个目标场上最多只有一个圆圈：旧的到期消失的同时生成新的。
     */
    public static final int RIPPLE_INTERVAL_TICKS = 20;

    /**
     * 监守者语音扩展的 SVC 距离哨兵：让 OpenAL 自身不衰减（也不触发客户端 distance+1 丢弃），
     * 实际音量曲线由客户端按小/大听距算出的 PCM 增益给出。
     */
    public static final float VOICE_EXTENDED_DISTANCE = 10000.0F;

    /**
     * 技能 1：深暗回响（3.4.43 重做）：释放瞬间以自身为中心向外搜索，
     * 每 0.1s 推进 4 格（40 格/s = 2 格/tick），无距离上限；显形 3s。
     */
    public static final int ECHO_REVEAL_TICKS = 60;
    /** 搜索波速：2 格/tick = 4 格/0.1s（用户 2026-10-22 口径） */
    public static final double ECHO_SCAN_BLOCKS_PER_TICK = 2.0D;
    /** 声音容错：波前到达前后各 0.5s（10t）内的声音都算数 */
    public static final int ECHO_SOUND_WINDOW_TICKS = 10;
    /** 扫描安全上限 35s（≈1400 格），防异常情况下队列永不清空 */
    public static final int ECHO_SCAN_MAX_TICKS = 700;
    /** 技能 1 消耗 5 金币（3.4.43 用户口径：10 → 5） */
    public static final int ECHO_COST = 5;

    /** 技能 2：音波尖啸：前方扇形（取水平夹角约 ±72°），半径 = 当前小范围听距（3.4.9） */
    public static final double SCREECH_MIN_DOT = 0.3D;
    public static final int SCREECH_SLOW_TICKS = 100;       // 缓慢 II 5s
    public static final int SCREECH_REVEAL_TICKS = 400;     // 显形 20s
    public static final int SCREECH_SPELLBREAK_TICKS = 400; // 破法 20s（禁背包/禁技能）

    /**
     * 技能 3：尖啸共鸣：整段出场动画 161/24 s ≈ 6.708s + 片头 1s 冻结（3.4.21）
     * = 7.708s（155t 硬控；镜头在这 155t 内持续缓慢推轨）。
     */
    public static final int RESONANCE_TICKS = 155;

    /** 深暗之域：总 20s；完全黑暗 4s + 正常 1s 循环 */
    public static final int DARKNESS_DURATION_TICKS = 400;
    public static final int DARKNESS_BLACK_TICKS = 80;
    public static final int DARKNESS_STEP_TICKS = 100;

    /** 600 档门槛：无敌 + 速度 II（3.4.9 起取代旧临时护盾） */
    public static final double INVINCIBLE_ANGER = 600.0D;
    /**
     * 无敌期间被攻击的扣愤怒档位（用户 2026-10-20 口径）：
     * ≥900 时每次扣 300；600~899 时每次扣 450。600 以上依旧无敌。
     */
    public static final double ANGER_HIT_TIER = 900.0D;
    public static final double ANGER_HIT_LOSS_HIGH = 300.0D;
    public static final double ANGER_HIT_LOSS_MID = 450.0D;
    /**
     * 每<b>击中</b>一名玩家扣除的愤怒值（用户 2026-10-20 口径；3.4.36 起从「击杀才扣」
     * 改为「只要击中就扣，不论是否击杀」——没击中不扣）。
     *
     * <p>3.4.37 用户口径：<b>只有愤怒 ≥900 时才扣</b>；600~900 之间打人不掉怒，
     * 900 以上打人仍扣 75。门槛复用 {@link #ANGER_HIT_TIER}。
     */
    public static final double HIT_ANGER_LOSS = 75.0D;
    /** 愤怒 ≥600 时全场播放专属音乐（原版监守者 5 种 roar 轮播），掉下 600 立即停止 */
    public static final double MUSIC_ANGER_THRESHOLD = 600.0D;
    /**
     * 愤怒 ≥600 的持续吼叫/专属音乐音量（3.5.6 用户口径：降到原来的 25%）。
     * 原值 0.75 → 0.75 × 0.25 = 0.1875。
     */
    public static final float MUSIC_VOLUME = 0.75F * 0.25F;
    /**
     * 尖啸体储存愤怒上限（用户 2026-10-21 口径：最多攒到 300）。
     * 达到 300（攒满）时共鸣才会触发全场硬控动画；不足 300 只有本人视角演出。
     */
    public static final double SHRIEKER_ANGER_MAX = 300.0D;
    /** 共鸣时尖啸体储存愤怒 ≥ 该值 → 全场硬控看爬出演出；否则只有本人锁固定机位/硬控（附近玩家仍能看到动画） */
    public static final double RESONANCE_BIG_ANGER = SHRIEKER_ANGER_MAX;

    // ---- 愤怒收益（2026-10-19：人数不封顶；衰减按存活人数分三档；600 以上强制掉） ----
    /** 小范围来源：每个 +0.5 愤怒/秒（不封顶） */
    public static final double ANGER_SMALL_RATE = 0.5D;
    /** 大范围额外来源（小范围外）：每个 +0.2 愤怒/秒（不封顶） */
    public static final double ANGER_LARGE_RATE = 0.2D;
    /** 大范围无人：每存活玩家每秒衰减 0.30（原 0.10 的三倍；30 人约 -9/s） */
    public static final double ANGER_DECAY_NO_LARGE_PER_ALIVE = 0.30D;
    /** 小范围无人但大范围有人：每存活玩家每秒衰减 0.02（30 人约 -0.6/s） */
    public static final double ANGER_DECAY_NO_SMALL_PER_ALIVE = 0.02D;
    /**
     * 常态愤怒上限（用户 2026-10-20 口径）：650 以内按正常收益/衰减计算并封顶 650；
     * 超过 650（只可能来自尖啸体共鸣转移/商店购买）后不再增加，改为每秒固定 -4。
     */
    public static final double ANGER_HIGH_THRESHOLD = 650.0D;
    /** 高压状态每秒固定衰减 4（不增加；3.4.12 用户口径：5 → 4） */
    public static final double ANGER_HIGH_DECAY_PER_SECOND = 4.0D;

    /**
     * 每秒愤怒收益（每个 20t 结算一次），人数不封顶。
     * 近距：每个人 +0.5；远距（小范围外）：每个人 +0.2。
     * 只有近距来源时：3 人约 6 分 40 秒到 600；10 人约 2 分钟；30 人约 40 秒（均为旧口径，仅作节奏参考）。
     */
    public static double angerGain(int smallSources, int largeSources) {
        int small = Math.max(0, smallSources);
        int largeOnly = Math.max(0, largeSources - small);
        return small * ANGER_SMALL_RATE + largeOnly * ANGER_LARGE_RATE;
    }

    /**
     * 每秒愤怒衰减（按当前存活玩家数分级）：
     * - 小范围有人：不掉（只涨）；
     * - 小范围没人、大范围有人：0.02 × 存活人数；
     * - 大范围没人：0.30 × 存活人数（掉得特别快；用户 2026-10-19 要求改成原 0.10 的三倍）。
     */
    public static double angerDecay(int smallSources, int largeSources, int alivePlayers) {
        if (smallSources > 0) return 0.0D;
        int alive = Math.max(1, alivePlayers);
        return largeSources > 0
                ? alive * ANGER_DECAY_NO_SMALL_PER_ALIVE
                : alive * ANGER_DECAY_NO_LARGE_PER_ALIVE;
    }

    /** 购买尖啸体冷却 10s */
    public static final int SHRIEKER_BUY_COOLDOWN_TICKS = 200;

    /**
     * 深暗之域自身冷却 300s（用户 2026-10-21 口径：正常 CD 与正常杀手熄灯一样是 300s）。
     * 其他玩家/杀手仍只吃 {@code GameConstants.getBlackoutCooldownGlobal()} 的共享冷却。
     */
    public static final int DEEP_DARK_COOLDOWN_TICKS = 300 * 20;

    /**
     * 幽匿声爆购买冷却：与杀手手雷的实际物品冷却保持一致（SRE 默认 grenadeCooldown=300s）。
     * 3.4.45 起幽匿声爆不再是 SRE 手雷，而是本模组的蓄力音波武器。
     */
    public static final int SONIC_BOMB_BUY_COOLDOWN_TICKS = 300 * 20;

    /** 杀手疯魔（PSYCHO_MODE）当前实际冷却（tick）：优先取 SRE 已加载的冷却表，退回配置值。 */
    public static int psychoCooldownTicks() {
        Integer table = GameConstants.ITEM_COOLDOWNS.get(TMMItems.PSYCHO_MODE);
        if (table != null && table > 0) return table;
        return Math.max(0, SREConfig.instance().psychoModeCooldown) * 20;
    }

    /** 杀手手雷当前实际冷却（tick）：与杀手手雷（GRENADE）使用同一张冷却表。 */
    public static int grenadeCooldownTicks() {
        Integer table = GameConstants.ITEM_COOLDOWNS.get(TMMItems.GRENADE);
        if (table != null && table > 0) return table;
        return 300 * 20;
    }

    /** 幽匿声爆购买冷却（tick）：与杀手手雷实际物品冷却一致。 */
    public static int sonicBombBuyCooldownTicks() {
        return grenadeCooldownTicks();
    }

    // ---- 幽匿声爆（3.4.45：蓄力音波武器） ----
    /**
     * 物品使用总时长：取弓同款 72000t，保证 5s 上限只在 {@code releaseUsing} 里做数值截断，
     * 不会在 5s 触发 {@code finishUsingItem}（原版该路径不调 {@code releaseUsing}）。
     * 按住超过 5s 仍是最大射程 15 格。
     */
    public static final int SONIC_BOMB_USE_DURATION = 72000;
    /** 满蓄力 5s */
    public static final int SONIC_BOMB_MAX_CHARGE_TICKS = 100;
    /** 每秒增加的射程（格） */
    public static final double SONIC_BOMB_BLOCKS_PER_SECOND = 3.0D;
    /** 最低射程（蓄力不到 1s 也按 3 格算） */
    public static final double SONIC_BOMB_MIN_DISTANCE = 3.0D;
    /** 最高射程（5s） */
    public static final double SONIC_BOMB_MAX_DISTANCE = 15.0D;
    /** 圆锥段长度：0~5 格半径线性增长，5 格之后半径固定（圆柱） */
    public static final double SONIC_BOMB_CONE_LENGTH = 5.0D;
    /** 圆锥半角 arctan(1/5)≈11.31°；5 格处半径恰为 1 格（之后保持该半径的圆柱） */
    public static final double SONIC_BOMB_TAN_HALF_ANGLE = 1.0D / 5.0D;
    /**
     * 蓄力音效音量（3.4.49）：MC 线性衰减的可听距离 = 音量 × 16 格，
     * 服务端也只把声音包发给该半径内的玩家。1.0 → 声源处最大声、16 格处衰减到 0。
     */
    public static final float SONIC_BOMB_CHARGE_VOLUME = 1.0F;
    /** 音波圆圈间隔（格） */
    public static final double SONIC_BOMB_RING_SPACING = 3.0D;
    /** 第一个圆圈（3 格处）的粒子缩放（quadSize；原版音波固定 1.5） */
    public static final float SONIC_BOMB_RING_BASE_SCALE = 1.5F;
    /** 每远一个 3 格圆圈，缩放增加量（15 格处为 3.1） */
    public static final float SONIC_BOMB_RING_SCALE_STEP = 0.4F;

    /** 手臂各档冷却（tick）：600→3s，300/200→7s，100→10s，无档→15s */
    public static int armCooldownTicks(double anger) {
        if (anger >= 600.0D) return 60;
        if (anger >= 200.0D) return 140; // 200/300 档均为 -8s
        if (anger >= 100.0D) return 200; // -5s
        return 300;                      // 15s
    }

    /**
     * 愤怒值当前能抵挡的枪击/即死攻击层数（与 {@link WardenInvincibilityHandler} 扣怒规则一致）：
     * 愤怒 &lt;600 → 0 层（不显示 HUD）；
     * 600~899 → 1 层（第一击按 600~899 档扣 450，跌破 600）；
     * ≥900 → 先在 ≥900 档每击扣 300，降到 600~899 后再吃 1 层 -450。
     * 例：600~899=1 层，900~1199=2 层，1200~1499=3 层，1500~1799=4 层。
     * 实时读取当前愤怒计算；脱离 600 立即返回 0（HUD 立即隐藏）。
     */
    public static int shieldLayers(double anger) {
        if (!(anger >= INVINCIBLE_ANGER)) return 0;
        if (anger < ANGER_HIT_TIER) return 1;
        double highHits = Math.floor((anger - ANGER_HIT_TIER) / ANGER_HIT_LOSS_HIGH) + 1.0D;
        if (highHits >= Integer.MAX_VALUE - 1.0D) return Integer.MAX_VALUE;
        // ≥900 的每击 -300 后必落在 [600,900)，再命中最后 1 层（-450，该击仍免死）。
        return (int) highHits + 1;
    }

    /** 愤怒档位：0 / 100 / 200 / 300 / 600 */
    public static int angerTier(double anger) {
        if (anger >= 600.0D) return 600;
        if (anger >= 300.0D) return 300;
        if (anger >= 200.0D) return 200;
        if (anger >= 100.0D) return 100;
        return 0;
    }

    /** 以玩家胸口作为声音/波纹中心点 */
    public static net.minecraft.world.phys.Vec3 chest(net.minecraft.world.entity.LivingEntity entity) {
        return new net.minecraft.world.phys.Vec3(
                entity.getX(),
                entity.getY() + entity.getBbHeight() * 0.66D,
                entity.getZ());
    }

    /** 尖啸体方块标记前缀（customName） */
    public static final ResourceLocation SHRIEKER_MARKER = ResourceLocation.fromNamespaceAndPath(MOD_ID, "warden_shrieker");
    public static final String SHRIEKER_MARKER_PREFIX = SHRIEKER_MARKER + ":";

    public static String shriekerMarker(java.util.UUID owner) {
        return SHRIEKER_MARKER_PREFIX + owner;
    }
}
