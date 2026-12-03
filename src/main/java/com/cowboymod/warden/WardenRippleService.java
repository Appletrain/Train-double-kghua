package com.cowboymod.warden;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 大范围听距的「声音圆圈」：事件化，而不是每 tick 跟随（用户 2026-10-19 口径）。
 *
 * <p>规则：
 * <ul>
 *   <li>目标在大范围听距内、且不在小范围听距内（小范围只发光，不叠圆圈）；</li>
 *   <li>目标未处于技能显形（显形本身已发光，圆圈让位）；</li>
 *   <li>每发生一次「新声音」且冷却已过 → 在目标<b>当时</b>的胸口生成一个固定坐标圆圈；</li>
 *   <li>圆圈生命周期 {@link WardenConstants#RIPPLE_TICKS}=20t（1s）：<b>无动画</b>，
 *       原地停留 1s 后直接消失（3.4.24 用户口径，降低人多时的渲染开销）；</li>
 *   <li>生成间隔 {@link WardenConstants#RIPPLE_INTERVAL_TICKS}=20t（1s）：持续发声时每 1s
 *       刷新一个小圆环，每个目标场上最多只有一个；间隔内的声音只吞掉、不补发。</li>
 * </ul>
 *
 * <p>服务端只维护「每条圆圈属于哪个目标、固定坐标、到期 tick」，随 4t 快照下发给监守者；
 * 客户端按 id 去重并按本地 endTick 移除。所有方法都在服务端主线程调用。
 */
public final class WardenRippleService {
    private WardenRippleService() {}

    /** 一条已生成的圆圈（坐标为生成瞬间的固定世界坐标）。 */
    public record Ripple(int id, UUID target, double x, double y, double z, long until) {}

    private static final class TargetState {
        long lastSeen = -1L;
        long nextAllowed;
    }

    /** warden → target → 声音游标/冷却。 */
    private static final Map<UUID, Map<UUID, TargetState>> STATES = new HashMap<>();
    /** warden → 活跃圆圈（生命周期 20t=1s、生成间隔 20t=1s → 同一目标最多一个）。 */
    private static final Map<UUID, List<Ripple>> RIPPLES = new HashMap<>();

    private static int nextId = 1;

    /**
     * 每个服务端 tick、对每个存活监守者调用一次。
     *
     * @param shriekerCenter 当前尖啸体中心（没有则为 null）；3.4.43 起与监守者胸口合并成一张听觉场，
     *                       判定用「到任一中心的最近距离」。
     */
    public static void tick(ServerPlayer warden, WardenPlayerComponent comp, long now,
                            Vec3 shriekerCenter) {
        if (warden == null || comp == null) return;
        ServerLevel level = warden.serverLevel();
        UUID wardenId = warden.getUUID();

        Map<UUID, TargetState> states = STATES.computeIfAbsent(wardenId, k -> new HashMap<>());
        List<Ripple> ripples = RIPPLES.computeIfAbsent(wardenId, k -> new ArrayList<>());
        ripples.removeIf(r -> r.until() <= now);
        // 离线目标的状态不长期保留
        states.keySet().removeIf(id -> level.getPlayerByUUID(id) == null);

        Vec3 ear = WardenConstants.chest(warden);
        double small = comp.smallRadius();
        double large = comp.largeRadius();

        for (ServerPlayer target : level.players()) {
            if (target == warden || target.isSpectator() || !target.isAlive()) continue;
            Vec3 chest = WardenConstants.chest(target);
            // 3.4.43 尖啸体共享视野：取到监守者胸口 / 尖啸体中心的最近距离。
            double dWarden = chest.distanceTo(ear);
            double dShrieker = shriekerCenter == null ? Double.MAX_VALUE : chest.distanceTo(shriekerCenter);
            double distance = Math.min(dWarden, dShrieker);

            // 小范围（发光）与范围外都不出圆圈；显形也跟着发光 → 一律让位。
            if (distance <= small || distance > large
                    || comp.revealRemaining(target.getUUID()) > 0L) {
                states.remove(target.getUUID());
                continue;
            }

            UUID targetId = target.getUUID();
            long sound = WardenSoundLedger.lastSoundTick(targetId);
            TargetState state = states.get(targetId);
            if (state == null) {
                state = new TargetState();
                states.put(targetId, state);
                // 刚进入大范围时不要补发进入前的旧声音；只有本 tick/上一 tick 的新鲜声音才算。
                state.lastSeen = sound >= now - 1L ? sound - 1L : sound;
            }
            if (sound <= state.lastSeen) continue;
            state.lastSeen = sound;

            // 冷却期内的声音直接吞掉（不排队、不补发），避免沉默后突然冒圈。
            if (now < state.nextAllowed) continue;
            state.nextAllowed = now + WardenConstants.RIPPLE_INTERVAL_TICKS;
            ripples.add(new Ripple(nextId++, targetId,
                    chest.x, chest.y, chest.z, now + WardenConstants.RIPPLE_TICKS));
        }
    }

    /** 取「该监守者视角下、该目标」最新的活跃圆圈；没有返回 null。 */
    public static Ripple rippleOf(ServerPlayer warden, UUID target) {
        if (warden == null || target == null) return null;
        List<Ripple> list = RIPPLES.get(warden.getUUID());
        if (list == null || list.isEmpty()) return null;
        // 生命周期与生成间隔都是 1s：通常只有一条；取最新一条下发，
        // 旧的由客户端按本地 endTick 到期移除。
        for (int i = list.size() - 1; i >= 0; i--) {
            Ripple ripple = list.get(i);
            if (target.equals(ripple.target())) return ripple;
        }
        return null;
    }

    /** 监守者离开角色/回合结束：清掉其全部状态与圆圈。 */
    public static void clearWarden(UUID wardenId) {
        if (wardenId == null) return;
        STATES.remove(wardenId);
        RIPPLES.remove(wardenId);
    }

    /** 目标断线：清掉所有监守者视角下该目标的状态与圆圈。 */
    public static void clearTarget(UUID targetId) {
        if (targetId == null) return;
        for (Map<UUID, TargetState> states : STATES.values()) {
            states.remove(targetId);
        }
        for (List<Ripple> ripples : RIPPLES.values()) {
            ripples.removeIf(r -> targetId.equals(r.target()));
        }
    }

    public static void clear() {
        STATES.clear();
        RIPPLES.clear();
    }
}
