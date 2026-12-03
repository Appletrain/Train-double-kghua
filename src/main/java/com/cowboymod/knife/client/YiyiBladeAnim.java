package com.cowboymod.knife.client;

import com.cowboymod.knife.YiyiBlade;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 「一一刃」的六段状态机（3.4.88）—— <b>所有玩家</b>共用一份，不只是本地玩家。
 *
 * <p>3.4.73 起第一人称的 {@link YiyiBladeClient} 自带一份「只跟本地玩家」的状态；
 * 用户要求「一一刃/一一圣刃的动作也跟刚刚制作球棒一样第三人称可见」后，第三人称（F5 自看
 * 与别人眼里）也需要同一份状态。为了**第一/第三人称绝不各说各话**，这里按实体 id 统一推进，
 * 第一人称的 {@link YiyiBladeClient#clip} 也改成读这一份。
 *
 * <p>用户口径（2026-11-11 第五条）：
 * <ul>
 *   <li>右键举刀<b>会直接打断左键攻击</b>：左键动作播放期间按下右键，立刻切到「举刀」；</li>
 *   <li>举起（{@code isUsingItem}）→ 举刀（0.33333s）→ 循环举刀持续（1.04167s）；</li>
 *   <li>松手 → 落刀（4.79167s）→ 手持循环；</li>
 *   <li>左键 → 攻击（5.0s）→ 手持循环（若右键仍按着则回举刀）。</li>
 * </ul>
 *
 * <p>第一人称之外的玩家靠实体元数据同步的 {@code isUsingItem()/getUsedItemHand()} 与
 * {@code swinging/swingTime} 驱动，与本地玩家同一套判定。
 */
public final class YiyiBladeAnim {

    public enum Phase { DRAW, HOLD, RAISE, RAISE_LOOP, LOWER, ATTACK }

    private static final Map<Integer, State> STATES = new ConcurrentHashMap<>();

    private YiyiBladeAnim() {}

    private static final class State {
        Phase phase = Phase.HOLD;
        long phaseStart;
        long holdStart;
        boolean equipped;
        boolean wasUsing;
        boolean wasSwinging;
    }

    // ────────────────────────── 查询 ──────────────────────────

    /** 当前该画哪段；主手不是一一刃时返回 {@code HOLD}（调用方本来就会先判定物品）。 */
    public static Phase phase(AbstractClientPlayer player) {
        State s = live(player);
        return s == null ? Phase.HOLD : s.phase;
    }

    /** 当前段对应的烘焙文件（第一/第三人称同一份口径）。 */
    public static ResourceLocation model(AbstractClientPlayer player) {
        return switch (phase(player)) {
            case DRAW -> YiyiBladeClient.DRAW;
            case RAISE -> YiyiBladeClient.RAISE;
            case RAISE_LOOP -> YiyiBladeClient.RAISE_LOOP;
            case LOWER -> YiyiBladeClient.LOWER;
            case ATTACK -> YiyiBladeClient.ATTACK;
            case HOLD -> YiyiBladeClient.HOLD;
        };
    }

    /**
     * 当前该画的「模型 + 时刻」。不是一一刃 / 没有世界时返回 {@code null}。
     *
     * <p>与旧版 {@link YiyiBladeClient#currentClip} 的差别只有一处：现在对**任意**玩家都有效，
     * 第一人称由 {@code YiyiBladeClient} 自己限定「仅本地玩家」。
     */
    public static Clip clip(AbstractClientPlayer player, float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        if (player == null || mc.level == null) return null;
        if (!YiyiBlade.isYiyiBlade(player.getMainHandItem())) return null;

        State s = live(player);
        if (s == null) return new Clip(YiyiBladeClient.DRAW, 0.0F);   // tick 还没跑到的那一帧
        long now = mc.level.getGameTime();
        float seconds = (now - s.phaseStart + partialTick) / 20.0F;
        return switch (s.phase) {
            case DRAW -> new Clip(YiyiBladeClient.DRAW, Math.min(seconds, YiyiBladeClient.DRAW_LEN));
            case RAISE -> new Clip(YiyiBladeClient.RAISE, Math.min(seconds, YiyiBladeClient.RAISE_LEN));
            case RAISE_LOOP -> new Clip(YiyiBladeClient.RAISE_LOOP,
                    wrap(seconds, YiyiBladeClient.RAISE_LOOP_LEN));
            case LOWER -> new Clip(YiyiBladeClient.LOWER, Math.min(seconds, YiyiBladeClient.LOWER_LEN));
            case ATTACK -> new Clip(YiyiBladeClient.ATTACK, Math.min(seconds, YiyiBladeClient.ATTACK_LEN));
            case HOLD -> new Clip(YiyiBladeClient.HOLD,
                    wrap((now - s.holdStart + partialTick) / 20.0F, YiyiBladeClient.HOLD_LEN));
        };
    }

    /**
     * 渲染期兜底：主手换成一刀的那个 tick 之前可能已经先渲染过一帧，
     * 这里在查询时把装备边沿立刻补上——与 {@link #tick} 里写的是同一套状态。
     */
    private static State live(AbstractClientPlayer player) {
        if (player == null) return null;
        State s = STATES.get(player.getId());
        if (s == null) return null;
        Minecraft mc = Minecraft.getInstance();
        long now = mc.level == null ? 0L : mc.level.getGameTime();
        boolean holding = YiyiBlade.isYiyiBlade(player.getMainHandItem());
        if (holding && !s.equipped) {
            begin(s, player, now);
        } else if (!holding && s.equipped) {
            reset(s, now);
        }
        return s;
    }

    // ────────────────────────── 渲染插值 ──────────────────────────

    /** 渲染插值（{@code ageInTicks - tickCount}，由 {@code YiyiBladeArmMixin} 每帧写好）。 */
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
        ClientTickEvents.END_CLIENT_TICK.register(YiyiBladeAnim::tick);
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
            if (!YiyiBlade.isYiyiBlade(main)) {
                reset(s, now);
                continue;
            }
            boolean using = player.isUsingItem()
                    && player.getUsedItemHand() == InteractionHand.MAIN_HAND;
            if (!s.equipped) {
                begin(s, player, now);
                continue;
            }

            // 左键：swingTime 从 −1 起算，起始两 tick 视为一次新挥击（与一一圣刃同一口径）。
            // ★ 用户 2026-11-11：举刀会直接打断左键——右键起手优先于攻击。
            boolean swinging = player.swinging && player.swingTime <= 1;
            if (using && !s.wasUsing) {
                s.phase = Phase.RAISE;
                s.phaseStart = now;
            } else if (!using && swinging && !s.wasSwinging) {
                // 举刀（右键按住）期间左键一律不触发攻击：用户口径「举刀会直接阻断左键」。
                // 左键动作**已经在播**时再按右键，上面那条 RAISE 分支会立刻接走。
                s.phase = Phase.ATTACK;
                s.phaseStart = now;
            } else if (!using && s.wasUsing
                    && (s.phase == Phase.RAISE || s.phase == Phase.RAISE_LOOP)) {
                s.phase = Phase.LOWER;
                s.phaseStart = now;
            }
            s.wasUsing = using;
            s.wasSwinging = swinging;

            switch (s.phase) {
                case DRAW:
                    if (elapsedTicks(now, s) >= YiyiBladeClient.DRAW_LEN * 20.0F) {
                        s.phase = Phase.HOLD;
                        s.holdStart = now;
                    }
                    break;
                case RAISE:
                    if (elapsedTicks(now, s) >= YiyiBladeClient.RAISE_LEN * 20.0F) {
                        s.phase = Phase.RAISE_LOOP;
                        s.phaseStart = now;
                    }
                    break;
                case ATTACK:
                    if (elapsedTicks(now, s) >= YiyiBladeClient.ATTACK_LEN * 20.0F) {
                        // 播完回「手持」；期间右键还按着就重新起手举刀
                        s.phase = using ? Phase.RAISE : Phase.HOLD;
                        s.phaseStart = now;
                        if (!using) s.holdStart = now;
                    }
                    break;
                case LOWER:
                    if (elapsedTicks(now, s) >= YiyiBladeClient.LOWER_LEN * 20.0F) {
                        s.phase = Phase.HOLD;
                        s.holdStart = now;
                    }
                    break;
                default:
                    break;
            }
        }
    }

    private static void begin(State s, AbstractClientPlayer player, long now) {
        boolean using = player.isUsingItem()
                && player.getUsedItemHand() == InteractionHand.MAIN_HAND;
        s.equipped = true;
        s.wasUsing = using;
        s.wasSwinging = player.swinging && player.swingTime <= 1;
        s.phase = using ? Phase.RAISE : Phase.DRAW;
        s.phaseStart = now;
        s.holdStart = now;
    }

    private static void reset(State s, long now) {
        s.equipped = false;
        s.wasUsing = false;
        s.wasSwinging = false;
        s.phase = Phase.HOLD;
        s.phaseStart = now;
        s.holdStart = now;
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
