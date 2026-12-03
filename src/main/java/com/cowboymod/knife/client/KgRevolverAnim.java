package com.cowboymod.knife.client;

import com.cowboymod.knife.KgRevolver;
import com.cowboymod.knife.KgRevolverSounds;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.item.ItemStack;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * kg 左轮的四段状态机（3.4.80）—— <b>所有玩家</b>共用一份，不只是本地玩家。
 *
 * <p>为什么不像 {@link YiyiHolyBladeClient} 那样只存本地玩家：用户要求「第三人称也能看到
 * 动作、手臂联动」，F5 自看和别人眼里的动作都靠这里的时间推进。所以按<b>实体 id</b>存状态，
 * 客户端每 tick 扫一遍 {@code level.players()} 推进。
 *
 * <p>三段与烘焙 txt 一一对应（改动画必须同步改这里的常量）：
 * <table>
 *   <tr><th>状态</th><th>模型</th><th>时长</th><th>进入条件</th><th>退出</th></tr>
 *   <tr><td>HOLD</td><td>kg_revolver_draw 的末帧</td><td>—</td><td>默认 / 任一段播完</td><td>—</td></tr>
 *   <tr><td>DRAW</td><td>kg_revolver_draw</td><td>2.5s once</td><td>主手刚变成这张皮</td><td>播完 → HOLD</td></tr>
 *   <tr><td>FIRE</td><td>kg_revolver_fire</td><td>4.75s once</td><td>收到 {@code ShootMuzzleS2CPayload}</td><td>播完 → HOLD</td></tr>
 *   <tr><td>MELEE</td><td>kg_revolver_melee</td><td>7.75s once</td><td>左键挥击上升沿</td><td>播完 → HOLD</td></tr>
 * </table>
 *
 * <p><b>没有「待机」段</b>（用户 2026-11-10 第三版口径：「待机动画是直接不要了，就一直正常手持
 * 即可，也就是每个动画的结尾」）。作者 21:35 的 bbmodel 里三段动画的<b>最后一帧都是同一个持枪
 * 姿势</b>（{@code Right Arm} 90.4301/15.8573/2.9562 …），所以 HOLD 直接复用「拿出」的末帧，
 * 不需要额外一段 txt，也不会在段与段之间跳姿势。
 *
 * <p><b>3.4.82 两处修正</b>：①拨击锤时枪身跟着动 —— 根因不在 bbmodel，而是共用采样器
 * {@code NpcModelData.crSample} 把 Blockbench 只在 loop 动画里生效的「B 环绕替代」
 * 无条件套给了 once 动画，最后一段被早期键当第四控制点拽偏（拿出 1.75→2.5s 枪身 +13.7°）；
 * ②切枪瞬间闪一帧常态握持 —— {@link #live} 在渲染查询时补上装备边沿，不等 tick。
 *
 * <p><b>音效时刻 = 作者 bbmodel「效果」轨道上摆的节点</b>（用户 2026-11-10 原话「全部按照我
 * 放好的位置来」）。只有<b>本地玩家</b>播这些音效，且开关关掉时一个都不播
 * （见 {@link KgRevolverSounds#enabled}）。开枪声不在这张表里 —— 它是服务端广播的原版枪声，
 * 由 {@code KgRevolverSoundMixin} 在客户端逐人替换。
 */
public final class KgRevolverAnim {

    public static final float DRAW_LEN = 2.5F;
    public static final float FIRE_LEN = 4.75F;
    public static final float MELEE_LEN = 7.75F;

    /** {@code HOLD} = 常态手持（画「拿出」段的末帧）；三段 once 播完都回到这里。 */
    public enum Phase { HOLD, DRAW, FIRE, MELEE }

    /** 一条「某时刻播某音效」。 */
    private record Cue(float time, SoundEvent sound, float volume, float pitch) {}

    /** 作者效果轨道（秒）。开枪声刻意不在表里（走服务端广播替换）。 */
    private static final List<Cue> DRAW_CUES = List.of(
            new Cue(0.00000F, KgRevolverSounds.SPIN_GUN, 0.75F, 1.0F),
            new Cue(0.58333F, KgRevolverSounds.CYLINDER_OPEN, 0.80F, 1.0F),
            new Cue(1.20833F, KgRevolverSounds.CYLINDER_CLOSE, 0.80F, 1.0F),
            new Cue(1.75000F, KgRevolverSounds.HAMMER, 0.75F, 1.0F));

    private static final List<Cue> FIRE_CUES = List.of(
            new Cue(1.33333F, KgRevolverSounds.CYLINDER_OPEN, 0.80F, 1.0F),
            new Cue(2.66667F, KgRevolverSounds.LOAD, 0.80F, 1.0F),
            new Cue(3.33333F, KgRevolverSounds.CYLINDER_CLOSE, 0.80F, 1.0F),
            new Cue(3.95833F, KgRevolverSounds.HAMMER, 0.75F, 1.0F));

    private static final List<Cue> MELEE_CUES = List.of(
            new Cue(0.58333F, KgRevolverSounds.SPIN_CYLINDER, 0.75F, 1.0F),
            new Cue(2.41667F, KgRevolverSounds.SPIN_GUN, 0.75F, 1.0F),
            new Cue(4.41667F, KgRevolverSounds.TRIGGER, 0.75F, 1.0F),
            new Cue(5.50000F, KgRevolverSounds.SPIN_GUN, 0.75F, 1.0F),
            new Cue(7.00000F, KgRevolverSounds.HAMMER, 0.75F, 1.0F));

    private static final List<Cue> NONE = List.of();

    /** 每个玩家（按实体 id）的动画状态。 */
    private static final Map<Integer, State> STATES = new ConcurrentHashMap<>();

    private KgRevolverAnim() {}

    private static final class State {
        Phase phase = Phase.HOLD;
        long phaseStart;
        boolean equipped;
        boolean wasSwinging;
        int cueCursor;
        Phase cuePhase = Phase.HOLD;
        long cueStart;
    }

    // ────────────────────────── 查询 ──────────────────────────

    public static Phase phase(AbstractClientPlayer player) {
        State s = live(player);
        return s == null ? Phase.HOLD : s.phase;
    }

    /** 当前这段动画播到第几秒（once 段到点后夹在末尾；HOLD 恒为「拿出」末帧）。 */
    public static float time(AbstractClientPlayer player, float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        State s = live(player);
        if (s == null || mc.level == null) {
            return 0.0F;
        }
        long now = mc.level.getGameTime();
        return switch (s.phase) {
            case DRAW -> clamp((now - s.phaseStart + partialTick) / 20.0F, DRAW_LEN);
            case FIRE -> clamp((now - s.phaseStart + partialTick) / 20.0F, FIRE_LEN);
            case MELEE -> clamp((now - s.phaseStart + partialTick) / 20.0F, MELEE_LEN);
            // 常态手持 = 「拿出」段的末帧（三段动画的结尾都是这同一个姿势）
            case HOLD -> DRAW_LEN;
        };
    }

    /**
     * 渲染期兜底（3.4.82）：主手换成本皮的那个 tick 之前可能已经先渲染过一帧，
     * 若还按旧状态画，就会先闪一帧「常态握持」再播拿出（用户 2026-11-10 反馈）。
     * 这里在查询时把装备边沿立刻补上——与 {@link #tick} 里写的是同一套状态。
     */
    private static State live(AbstractClientPlayer player) {
        if (player == null) {
            return null;
        }
        State s = STATES.get(player.getId());
        if (s == null) {
            return null;
        }
        Minecraft mc = Minecraft.getInstance();
        long now = mc.level == null ? 0L : mc.level.getGameTime();
        boolean holding = KgRevolver.isKgRevolver(player.getMainHandItem());
        if (holding && !s.equipped) {
            s.equipped = true;
            s.wasSwinging = false;
            s.phase = Phase.DRAW;
            s.phaseStart = now;
            resetCues(s, Phase.DRAW, now);
        } else if (!holding && s.equipped) {
            s.equipped = false;
            s.wasSwinging = false;
            s.phase = Phase.HOLD;
            s.phaseStart = now;
            s.cuePhase = Phase.HOLD;
            s.cueCursor = 0;
        }
        return s;
    }

    /** 当前该画哪个模型（第三人称 / 第一人称同一份口径）。 */
    public static ResourceLocation model(AbstractClientPlayer player) {
        return switch (phase(player)) {
            case DRAW, HOLD -> KgRevolverClient.DRAW;
            case FIRE -> KgRevolverClient.FIRE;
            case MELEE -> KgRevolverClient.MELEE;
        };
    }

    // ────────────────────────── 触发 ──────────────────────────

    /** 服务端广播的「有人开枪了」：开火动画对<b>所有</b>追踪者播。 */
    public static void triggerFire(int entityId) {
        Minecraft mc = Minecraft.getInstance();
        State s = STATES.computeIfAbsent(entityId, k -> new State());
        long now = mc.level == null ? 0L : mc.level.getGameTime();
        s.phase = Phase.FIRE;
        s.phaseStart = now;
        // 开火段没有「开枪声」这一条（服务端广播负责），但装弹那几条要重头播
        resetCues(s, Phase.FIRE, now);
    }

    /** 渲染插值（{@code ageInTicks - tickCount}，由 {@code KgRevolverArmMixin} 每帧写好）。 */
    private static final Map<Integer, Float> PARTIAL = new ConcurrentHashMap<>();

    public static void setPartialTick(int entityId, float partialTick) {
        PARTIAL.put(entityId, partialTick);
    }

    public static float partialTick(AbstractClientPlayer player) {
        return player == null ? 0.0F : PARTIAL.getOrDefault(player.getId(), 0.0F);
    }

    public static void clear() {
        STATES.clear();
        PARTIAL.clear();
    }

    // ────────────────────────── 每 tick ──────────────────────────

    public static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(KgRevolverAnim::tick);
    }

    private static void tick(Minecraft mc) {
        if (mc.player == null || mc.level == null) {
            if (!STATES.isEmpty()) STATES.clear();
            return;
        }
        long now = mc.level.getGameTime();
        // 已经离开世界的实体：清掉，避免 map 无限增长
        STATES.keySet().removeIf(id -> mc.level.getEntity(id) == null);

        for (AbstractClientPlayer player : mc.level.players()) {
            State s = STATES.computeIfAbsent(player.getId(), k -> new State());
            ItemStack main = player.getMainHandItem();
            if (!KgRevolver.isKgRevolver(main)) {
                s.equipped = false;
                s.wasSwinging = false;
                s.phase = Phase.HOLD;
                s.phaseStart = now;
                s.cuePhase = Phase.HOLD;
                s.cueCursor = 0;
                continue;
            }
            if (!s.equipped) {
                s.equipped = true;
                s.wasSwinging = false;
                s.phase = Phase.DRAW;
                s.phaseStart = now;
                resetCues(s, Phase.DRAW, now);
                continue;
            }

            boolean swinging = player.swinging && player.swingTime <= 1;
            if (swinging && !s.wasSwinging
                    && (s.phase == Phase.HOLD || s.phase == Phase.DRAW)) {
                s.phase = Phase.MELEE;
                s.phaseStart = now;
                resetCues(s, Phase.MELEE, now);
            }
            s.wasSwinging = swinging;

            if (s.phase != Phase.HOLD) {
                float len = switch (s.phase) {
                    case DRAW -> DRAW_LEN;
                    case FIRE -> FIRE_LEN;
                    case MELEE -> MELEE_LEN;
                    case HOLD -> 0.0F;
                };
                if ((now - s.phaseStart) >= len * 20.0F) {
                    s.phase = Phase.HOLD;
                }
            }

            if (player == mc.player) {
                advanceCues(mc, player, s, now);
            }
        }
    }

    /** 本地玩家的音效游标：跨过某个计划时刻就播（1 tick = 50ms 精度）。 */
    private static void advanceCues(Minecraft mc, AbstractClientPlayer player, State s, long now) {
        if (s.cuePhase != s.phase) {
            // 段切换（例如 FIRE 被 IDLE 接走）：新段从切换那一刻重新计时
            resetCues(s, s.phase, now);
        }
        List<Cue> cues = cuesOf(s.phase);
        if (cues.isEmpty()) {
            return;
        }
        if (!KgRevolverSounds.enabled(player.getMainHandItem())) {
            s.cueCursor = cues.size();   // 关掉 = 一个都不播
            return;
        }
        float t = (now - s.cueStart) / 20.0F;
        while (s.cueCursor < cues.size() && cues.get(s.cueCursor).time() <= t) {
            Cue cue = cues.get(s.cueCursor++);
            KgRevolverSounds.playLocal(player, cue.sound(), cue.volume(), cue.pitch());
        }
    }

    private static void resetCues(State s, Phase phase, long now) {
        s.cuePhase = phase;
        s.cueStart = now;
        s.cueCursor = 0;
    }

    private static List<Cue> cuesOf(Phase phase) {
        return switch (phase) {
            case DRAW -> DRAW_CUES;
            case FIRE -> FIRE_CUES;
            case MELEE -> MELEE_CUES;
            default -> NONE;
        };
    }

    private static float clamp(double t, float len) {
        return (float) Math.max(0.0, Math.min(t, len));
    }
}
