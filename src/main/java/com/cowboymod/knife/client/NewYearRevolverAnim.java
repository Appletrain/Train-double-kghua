package com.cowboymod.knife.client;

import com.cowboymod.knife.KgRevolverSounds;
import com.cowboymod.knife.NewYearRevolver;
import com.cowboymod.knife.NewYearRevolverSounds;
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
 * 元旦限定左轮三套的四段状态机（3.5.3）—— 所有玩家共用一份，实现形式与
 * {@link KgRevolverAnim} 完全一致（按实体 id 存状态，客户端每 tick 扫一遍）。
 *
 * <p>动画与模板 {@code 元旦枪/成稿/*（元旦限定）.bbmodel} 一一对应：
 * <table>
 *   <tr><th>状态</th><th>模型</th><th>时长</th><th>进入条件</th><th>退出</th></tr>
 *   <tr><td>HOLD</td><td>newyear_*_draw 的末帧</td><td>—</td><td>默认 / 任一段播完</td><td>—</td></tr>
 *   <tr><td>DRAW</td><td>newyear_*_draw</td><td>3.54167s once</td><td>主手刚变成这三套之一</td><td>播完 → HOLD</td></tr>
 *   <tr><td>FIRE</td><td>newyear_*_fire</td><td>4.70833s once</td><td>收到开枪广播</td><td>播完 → HOLD</td></tr>
 *   <tr><td>MELEE</td><td>newyear_*_idle</td><td>4.0s once</td><td>左键挥击上升沿（原 K左轮G 的「左键」槽位）</td><td>播完 → HOLD</td></tr>
 * </table>
 *
 * <p>音效时刻 = 作者模板「效果」轨道上摆的节点（三套同表）：拿出 0.0s 播 draw；
 * 开枪 1.25s 播 action；待机 0.5s 播 action。开枪瞬间的 shot 音与服务端广播的原版
 * 左轮枪声替换走 {@code CowboyWeaponEffects}（与 K左轮G 相同），不重复放本地 cue。
 */
public final class NewYearRevolverAnim {

    public static final float DRAW_LEN = 3.54167F;
    public static final float FIRE_LEN = 4.70833F;
    public static final float MELEE_LEN = 4.0F;

    /** HOLD = 常态手持（画「拿出」段的末帧）；三段 once 播完都回到这里。 */
    public enum Phase { HOLD, DRAW, FIRE, MELEE }

    /** 一条「某时刻播某音效」。 */
    private record Cue(float time, SoundEvent sound, float volume, float pitch) {}

    private static final List<Cue> DRAW_CUES = List.of(
            new Cue(0.00000F, NewYearRevolverSounds.DRAW, 0.80F, 1.0F));

    private static final List<Cue> FIRE_CUES = List.of(
            new Cue(1.25000F, NewYearRevolverSounds.ACTION, 0.80F, 1.0F));

    private static final List<Cue> MELEE_CUES = List.of(
            new Cue(0.50000F, NewYearRevolverSounds.ACTION, 0.80F, 1.0F));

    private static final List<Cue> NONE = List.of();

    /** 每个玩家（按实体 id）的动画状态。 */
    private static final Map<Integer, State> STATES = new ConcurrentHashMap<>();

    private NewYearRevolverAnim() {}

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
            case HOLD -> DRAW_LEN;
        };
    }

    /** 渲染期兜底：主手换成本皮的那个 tick 之前可能已经先渲染过一帧。 */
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
        boolean holding = NewYearRevolver.isNewYear(player.getMainHandItem());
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
        NewYearRevolver.Variant variant = NewYearRevolver.variantOf(player.getMainHandItem());
        if (variant == null) {
            variant = NewYearRevolver.Variant.CRIMSON;
        }
        return switch (phase(player)) {
            case DRAW, HOLD -> NewYearRevolverClient.clip(variant, "draw");
            case FIRE -> NewYearRevolverClient.clip(variant, "fire");
            case MELEE -> NewYearRevolverClient.clip(variant, "idle");
        };
    }

    // ────────────────────────── 触发 ──────────────────────────

    /** 服务端广播的「有人开枪了」：开火动画对所有追踪者播。 */
    public static void triggerFire(int entityId) {
        Minecraft mc = Minecraft.getInstance();
        State s = STATES.computeIfAbsent(entityId, k -> new State());
        long now = mc.level == null ? 0L : mc.level.getGameTime();
        s.phase = Phase.FIRE;
        s.phaseStart = now;
        resetCues(s, Phase.FIRE, now);
    }

    /** 渲染插值（ageInTicks - tickCount，由 CowboyPoses 每帧写好）。 */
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
        ClientTickEvents.END_CLIENT_TICK.register(NewYearRevolverAnim::tick);
    }

    private static void tick(Minecraft mc) {
        if (mc.player == null || mc.level == null) {
            if (!STATES.isEmpty()) STATES.clear();
            return;
        }
        long now = mc.level.getGameTime();
        STATES.keySet().removeIf(id -> mc.level.getEntity(id) == null);

        for (AbstractClientPlayer player : mc.level.players()) {
            State s = STATES.computeIfAbsent(player.getId(), k -> new State());
            ItemStack main = player.getMainHandItem();
            if (!NewYearRevolver.isNewYear(main)) {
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
            resetCues(s, s.phase, now);
        }
        List<Cue> cues = cuesOf(s.phase);
        if (cues.isEmpty()) {
            return;
        }
        if (!KgRevolverSounds.enabled(player.getMainHandItem())) {
            s.cueCursor = cues.size();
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
