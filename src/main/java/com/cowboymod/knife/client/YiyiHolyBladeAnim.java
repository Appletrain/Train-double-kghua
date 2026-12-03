package com.cowboymod.knife.client;

import com.cowboymod.knife.YiyiHolyBlade;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 「一一圣刃」（球棒皮）的三段状态机（3.4.72；3.4.88 改为所有玩家共用）。
 *
 * <p>与 {@link YiyiBladeAnim} 同样的理由：用户要求「一一刃跟一一圣刃的动作也跟刚刚制作球棒
 * 一样第三人称可见」。第一人称（{@link YiyiHolyBladeClient}）与第三人称
 * （{@link YiyiHolyBladeThirdPerson} / {@code YiyiHolyBladeArmMixin}）读同一份状态。
 *
 * <p>用户口径（2026-11-04）：
 * <ul>
 *   <li>拿出球棒 → 播「拿出球棒」一次（0.5s），然后一直循环「待机」（1.20833s）；</li>
 *   <li>挥动（左键）→ 播「挥动球棒」一次（1.0s），播完回「待机」循环。</li>
 * </ul>
 *
 * <p>挥动用 {@code swinging}（起始两 tick 当上升沿）；远程玩家同样能从元数据读到。
 * 一一圣刃是<b>双手</b>握棒，第三人称两条手臂都绑（作者骨架自带 {@code Left_Arm}）。
 */
public final class YiyiHolyBladeAnim {

    public enum Phase { DRAW, IDLE, SWING }

    private static final Map<Integer, State> STATES = new ConcurrentHashMap<>();

    private YiyiHolyBladeAnim() {}

    private static final class State {
        Phase phase = Phase.IDLE;
        long phaseStart;
        long idleStart;
        boolean equipped;
        boolean wasSwinging;
    }

    // ────────────────────────── 查询 ──────────────────────────

    public static Phase phase(AbstractClientPlayer player) {
        State s = live(player);
        return s == null ? Phase.IDLE : s.phase;
    }

    public static ResourceLocation model(AbstractClientPlayer player) {
        return switch (phase(player)) {
            case DRAW -> YiyiHolyBladeClient.DRAW;
            case SWING -> YiyiHolyBladeClient.SWING;
            case IDLE -> YiyiHolyBladeClient.IDLE;
        };
    }

    /** 当前该画的「模型 + 时刻」；不是一一圣刃 / 没有世界时返回 {@code null}。 */
    public static Clip clip(AbstractClientPlayer player, float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        if (player == null || mc.level == null) return null;
        if (!YiyiHolyBlade.isYiyiHolyBlade(player.getMainHandItem())) return null;

        State s = live(player);
        if (s == null) return new Clip(YiyiHolyBladeClient.DRAW, 0.0F);
        long now = mc.level.getGameTime();
        float seconds = (now - s.phaseStart + partialTick) / 20.0F;
        return switch (s.phase) {
            case DRAW -> new Clip(YiyiHolyBladeClient.DRAW,
                    Math.min(seconds, YiyiHolyBladeClient.DRAW_LEN));
            case SWING -> new Clip(YiyiHolyBladeClient.SWING,
                    Math.min(seconds, YiyiHolyBladeClient.SWING_LEN));
            case IDLE -> new Clip(YiyiHolyBladeClient.IDLE,
                    wrap((now - s.idleStart + partialTick) / 20.0F, YiyiHolyBladeClient.IDLE_LEN));
        };
    }

    private static State live(AbstractClientPlayer player) {
        if (player == null) return null;
        State s = STATES.get(player.getId());
        if (s == null) return null;
        Minecraft mc = Minecraft.getInstance();
        long now = mc.level == null ? 0L : mc.level.getGameTime();
        boolean holding = YiyiHolyBlade.isYiyiHolyBlade(player.getMainHandItem());
        if (holding && !s.equipped) {
            begin(s, player, now);
        } else if (!holding && s.equipped) {
            reset(s, now);
        }
        return s;
    }

    // ────────────────────────── 渲染插值 ──────────────────────────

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
        ClientTickEvents.END_CLIENT_TICK.register(YiyiHolyBladeAnim::tick);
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
            if (!YiyiHolyBlade.isYiyiHolyBlade(main)) {
                reset(s, now);
                continue;
            }
            if (!s.equipped) {
                begin(s, player, now);
                continue;
            }

            boolean swinging = player.swinging && player.swingTime <= 1;
            if (swinging && !s.wasSwinging) {
                s.phase = Phase.SWING;
                s.phaseStart = now;
            }
            s.wasSwinging = swinging;

            switch (s.phase) {
                case DRAW:
                    if (elapsedTicks(now, s) >= YiyiHolyBladeClient.DRAW_LEN * 20.0F) {
                        s.phase = Phase.IDLE;
                        s.idleStart = now;
                    }
                    break;
                case SWING:
                    if (elapsedTicks(now, s) >= YiyiHolyBladeClient.SWING_LEN * 20.0F) {
                        s.phase = Phase.IDLE;
                        s.idleStart = now;
                    }
                    break;
                default:
                    break;
            }
        }
    }

    private static void begin(State s, AbstractClientPlayer player, long now) {
        s.equipped = true;
        s.wasSwinging = false;
        s.phase = Phase.DRAW;
        s.phaseStart = now;
        s.idleStart = now;
    }

    private static void reset(State s, long now) {
        s.equipped = false;
        s.wasSwinging = false;
        s.phase = Phase.IDLE;
        s.phaseStart = now;
        s.idleStart = now;
    }

    private static float elapsedTicks(long now, State s) {
        return (float) (now - s.phaseStart);
    }

    private static float wrap(double t, float len) {
        if (len <= 0.0F) return 0.0F;
        double r = t % len;
        if (r < 0.0) r += len;
        return (float) r;
    }
}
