package com.cowboymod.knife.client;

import com.cowboymod.knife.KgSword;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * K护手剑的五段状态机（3.4.86）—— <b>所有玩家</b>共用一份，不只是本地玩家。
 *
 * <p>与 {@link KgRevolverAnim} 同样的理由：用户要求第三人称也能看到动作，F5 自看和别人
 * 眼里的动作都靠这里按<b>实体 id</b>推进。第一人称（{@link KgSwordClient}）和第三人称
 * （{@link KgSwordThirdPerson} / {@code KgSwordArmMixin}）读的是同一份状态，不会对不上。
 *
 * <p>用户口径（2026-11-11）：「拿出时先播放拿出动画，然后停留在播放动作结尾，第一次挥棒
 * 播放挥动1，然后停留在挥动1动作结尾，下一次挥棒播放挥动2，然后也停留在结尾，第三次则为
 * 挥动3，也停留在结尾，再下一次就重回挥动1，以此循环。」—— 作者当天重做后改为<b>四段挥击</b>，
 * 顺序变成 挥动1 → 2 → 3 → 4 → 1。
 *
 * <p>所以这里<b>没有待机段、没有任何循环</b>：每段的 {@link #time} 都夹在段长上，
 * 播完就停在末帧；下一段由下一次左键触发。五段的接缝在烘焙时已逐骨对齐
 * （拿出末帧 = 挥动1首帧、挥动1末帧 = 挥动2首帧 … 挥动4末帧 = 挥动1首帧，
 * 实测最大差 0.000000），停住再起下一段不会跳。
 *
 * <p>挥棒序号 {@link State#nextSwing} 只在<b>换到手上</b>时重置为 1。
 */
public final class KgSwordAnim {

    public static final float DRAW_LEN = 0.375F;
    public static final float SWING1_LEN = 0.5F;
    public static final float SWING2_LEN = 0.66667F;
    public static final float SWING3_LEN = 0.5F;
    public static final float SWING4_LEN = 0.75F;

    /** 没有 HOLD：拿出段末帧就是常态，其余每段都停在末帧。 */
    public enum Phase { DRAW, SWING1, SWING2, SWING3, SWING4 }

    /** 每个玩家（按实体 id）的动画状态。 */
    private static final Map<Integer, State> STATES = new ConcurrentHashMap<>();

    private KgSwordAnim() {}

    private static final class State {
        Phase phase = Phase.DRAW;
        long phaseStart;
        boolean equipped;
        /** 挥棒起始窗口内只触发一次；离开窗口才重新上膛。 */
        boolean swingArmed = true;
        /** 下一次挥棒播第几段：1 / 2 / 3 / 4，循环。 */
        int nextSwing = 1;
    }

    // ────────────────────────── 查询 ──────────────────────────

    public static Phase phase(AbstractClientPlayer player) {
        State s = live(player);
        return s == null ? Phase.DRAW : s.phase;
    }

    /** 当前这段动画播到第几秒（每段到点后夹在末尾，绝不回卷）。 */
    public static float time(AbstractClientPlayer player, float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        State s = live(player);
        if (s == null || mc.level == null) {
            return 0.0F;
        }
        long now = mc.level.getGameTime();
        return clamp((now - s.phaseStart + partialTick) / 20.0F, lenOf(s.phase));
    }

    /**
     * 渲染期兜底：主手换成本皮的那个 tick 之前可能已经先渲染过一帧，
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
        boolean holding = KgSword.isKgSword(player.getMainHandItem());
        if (holding && !s.equipped) {
            beginDraw(s, now);
        } else if (!holding && s.equipped) {
            s.equipped = false;
            s.swingArmed = false;
            s.nextSwing = 1;
            s.phase = Phase.DRAW;
            s.phaseStart = now;
        }
        return s;
    }

    /** 当前该画哪个模型（第三人称 / 第一人称同一份口径）。 */
    public static ResourceLocation model(AbstractClientPlayer player) {
        return switch (phase(player)) {
            case DRAW -> KgSwordClient.DRAW;
            case SWING1 -> KgSwordClient.SWING1;
            case SWING2 -> KgSwordClient.SWING2;
            case SWING3 -> KgSwordClient.SWING3;
            case SWING4 -> KgSwordClient.SWING4;
        };
    }

    public static float lenOf(Phase phase) {
        return switch (phase) {
            case DRAW -> DRAW_LEN;
            case SWING1 -> SWING1_LEN;
            case SWING2 -> SWING2_LEN;
            case SWING3 -> SWING3_LEN;
            case SWING4 -> SWING4_LEN;
        };
    }

    // ────────────────────────── 渲染插值 ──────────────────────────

    /** 渲染插值（{@code ageInTicks - tickCount}，由 {@code KgSwordArmMixin} 每帧写好）。 */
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
        ClientTickEvents.END_CLIENT_TICK.register(KgSwordAnim::tick);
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
            if (!KgSword.isKgSword(main)) {
                s.equipped = false;
                s.swingArmed = false;
                s.nextSwing = 1;
                s.phase = Phase.DRAW;
                s.phaseStart = now;
                continue;
            }
            if (!s.equipped) {
                beginDraw(s, now);
                continue;
            }

            // 挥击：原版每次攻击都会把 swingTime 重置为 −1（连击时 swinging 一直为真），
            // 所以「窗口内且已上膛」才算一次新挥击，窗口外重新上膛。
            boolean inStart = player.swinging && player.swingTime <= 1;
            if (!inStart) {
                s.swingArmed = true;
            } else if (s.swingArmed) {
                s.swingArmed = false;
                s.phase = switch (s.nextSwing) {
                    case 2 -> Phase.SWING2;
                    case 3 -> Phase.SWING3;
                    case 4 -> Phase.SWING4;
                    default -> Phase.SWING1;
                };
                s.nextSwing = (s.nextSwing % 4) + 1;
                s.phaseStart = now;
            }
        }
    }

    private static void beginDraw(State s, long now) {
        s.equipped = true;
        s.swingArmed = false;   // 换手瞬间不继承上一个物品的挥击状态
        s.nextSwing = 1;
        s.phase = Phase.DRAW;
        s.phaseStart = now;
    }

    private static float clamp(double t, float len) {
        return (float) Math.max(0.0, Math.min(t, len));
    }
}
