package com.cowboymod.warden.client;

import com.cowboymod.warden.WardenArmForm;
import com.kghua.npcai.data.NpcModelData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.resources.ResourceLocation;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 手臂特殊形态「悬浮拳」的客户端动画状态机（3.4.29）。
 *
 * <p>模型由 {@code tools/bake_warden_fist.py} 从
 * {@code 模型动画/监守者手臂600怒以上动画.bbmodel} 的 {@code punch_right} + {@code punch_left}
 * 两棵子树烘焙：82 骨 / 296 元素（左右各 41/148），三条动画各自一份 txt
 * （运行时一份 txt 只带一条动画）。3.4.33 起左手一并烘焙——三条右手动画本身对左右两侧骨骼
 * 都有完整轨道，合并同一份模型即可，动画名保持原 bbmodel 的「右手…」以便对照：
 * <ul>
 *   <li>{@link #START} 右手拳击起始 1.16667s，once——<b>拿出手臂时</b>播放；</li>
 *   <li>{@link #LOOP} 右手拳击循环 2.0s，loop——起始播完接着循环；</li>
 *   <li>{@link #UPPERCUT} 上勾拳 0.77083s，once——右键抬手攻击时插播，
 *       末帧与循环首帧同姿态，播完直接回到循环。</li>
 * </ul>
 *
 * <p>「拿出」= 主手/副手第一次出现<b>特殊形态</b>的手臂（组件 {@code western_cowboy:arm_special}）。
 * 收回手臂即清状态，下次拿出重新播起始。攻击包由 {@link WardenAnimClient#onPayload}
 * 的 {@code KIND_ATTACK} 转发进来（服务端 CD 校验通过才广播，见 WardenArmAttackHandler）。
 */
public final class WardenFistClient {
    private WardenFistClient() {}

    public static final ResourceLocation START = id("npc_fist_start.txt");
    public static final ResourceLocation LOOP = id("npc_fist_loop.txt");
    public static final ResourceLocation UPPERCUT = id("npc_fist_uppercut.txt");

    /** 一次绘制需要的「模型 + 时刻（秒）」。 */
    public record Clip(ResourceLocation model, float time) {}

    private static final class State {
        final long specialSince;
        long uppercutAt = -1L;

        State(long specialSince) {
            this.specialSince = specialSince;
        }
    }

    private static final Map<UUID, State> STATES = new HashMap<>();

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath("western_cowboy", path);
    }

    /** 后台预载三份模型（约 1MB txt），避免第一次拿出悬浮拳卡一帧。 */
    public static void preload() {
        NpcModelData.get(START);
        NpcModelData.get(LOOP);
        NpcModelData.get(UPPERCUT);
    }

    public static void clearAll() {
        STATES.clear();
    }

    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            STATES.clear();
            return;
        }
        long now = WardenClient.now();
        for (AbstractClientPlayer player : mc.level.players()) {
            UUID id = player.getUUID();
            if (WardenArmForm.hasSpecialArm(player)) {
                STATES.computeIfAbsent(id, key -> new State(now));
            } else {
                // 收回手臂/切回普通形态（监守者愤怒跌破 600）→ 悬浮拳立即消失，
                // 下次拿出重新播放起始动画。
                STATES.remove(id);
            }
        }
        // 实体离开视野/卸载：状态没有意义，清掉避免 UUID 表长期累积
        STATES.keySet().removeIf(id -> mc.level.getPlayerByUUID(id) == null);
    }

    /** 服务端广播了一次通过 CD 的挥击 → 插播上勾拳。 */
    public static void onAttack(UUID id) {
        if (id == null) return;
        State state = STATES.get(id);
        if (state == null) return;   // 不在特殊形态（普通形态走原版手臂动画）
        state.uppercutAt = WardenClient.now();
    }

    /**
     * 当前应绘制的模型与时刻；不在特殊形态返回 {@code null}。
     *
     * <p>时间基准与 {@link WardenAnimClient} 一致：本地 gameTime + partialTick。
     * 上勾拳播完后循环相位从「上勾拳结束时刻」重新起算——烘焙时末帧与循环首帧对齐，
     * 所以切换处无跳变。
     */
    public static Clip clip(UUID id, float partialTick) {
        if (id == null) return null;
        State state = STATES.get(id);
        if (state == null) return null;
        double now = (WardenClient.now() + (double) partialTick) / 20.0;

        if (state.uppercutAt >= 0L) {
            double attackStart = state.uppercutAt / 20.0;
            double t = now - attackStart;
            double uppercutLen = length(UPPERCUT);
            if (t < uppercutLen) {
                return new Clip(UPPERCUT, (float) Math.max(0.0, t));
            }
            return new Clip(LOOP, wrap(now - attackStart - uppercutLen, length(LOOP)));
        }

        double t = now - state.specialSince / 20.0;
        double startLen = length(START);
        if (t < startLen) {
            return new Clip(START, (float) Math.max(0.0, t));
        }
        return new Clip(LOOP, wrap(t - startLen, length(LOOP)));
    }

    /** 该玩家是否应绘制悬浮拳（= 主手/副手持有特殊形态手臂）。 */
    public static boolean isSpecial(AbstractClientPlayer player) {
        return WardenArmForm.hasSpecialArm(player);
    }

    private static double length(ResourceLocation model) {
        NpcModelData.Model data = NpcModelData.get(model);
        return data == null ? 0.0 : data.length();
    }

    private static float wrap(double t, double len) {
        if (len <= 0.0) return 0.0F;
        double r = t % len;
        if (r < 0.0) r += len;
        return (float) r;
    }
}
