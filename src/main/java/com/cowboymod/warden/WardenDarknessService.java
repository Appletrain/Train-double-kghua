package com.cowboymod.warden;

import com.cowboymod.WesternCowboyComponent;
import com.cowboymod.warden.network.WardenVeilPayload;
import io.wifi.starrailexpress.cca.SREGameWorldComponent;
import io.wifi.starrailexpress.cca.SREWorldBlackoutComponent;
import io.wifi.starrailexpress.index.TMMSounds;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.ItemStack;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

/**
 * 深暗之域 / 尖啸共鸣黑暗会话（方案 §15.4）。
 *
 * <p>实现方式（3.4.46 重做）：不再给目标强制装备「深暗之幕」头盔物品，
 * 改为服务端按玩家下发 {@link WardenVeilPayload}（S2C 布尔），客户端
 * {@code WardenClient#isVeilActive()} 为 true 时由 Gui/Screen 叠层画纯黑。
 *
 * <p>用户 2026-10-23 口径：全黑物品不要占装备栏（旧实现戴在头盔位，会把头盔顶掉；
 * 且决斗快照会把已经戴着的 veil 存进背包，决斗结束后永久残留 = 一直全黑）。
 * 改成纯客户端状态后：没有物品、没有装备栏占用、决斗快照也不可能再把它带出来。
 *
 * <ul>
 *   <li>深暗之域：总 20s = 4 轮「4s 黑 + 1s 正常」，只对非杀手阵营的存活非旁观玩家；
 *       开启期间全场（任意维度）每 2s 播一次原版监守者靠近心跳音效；</li>
 *   <li>共鸣（3.4.8 起）：不再蒙黑幕，改为给<b>非杀手阵营</b>玩家原版「黑暗脉动」
 *       （{@link MobEffects#DARKNESS}，可隐约看见）；队友完全不受黑暗影响；
 *       所有非监守者仍吃缓慢 V（与 3.4.4 之前一致）；</li>
 *   <li>3.4.46：决斗中的双方完全不受深暗之域 / 共鸣影响（不给黑暗、不给全黑、
 *       不给缓慢）；决斗开始时如果已经在黑幕里，立即结束会话。</li>
 * </ul>
 */
public final class WardenDarknessService {
    private WardenDarknessService() {}

    public enum Kind { DEEP_DARK, RESONANCE }

    private static final Map<UUID, Session> SESSIONS = new HashMap<>();

    /** 全场心跳音效的结束时刻 / 下一次播放时刻（overworld gameTime）。 */
    private static long heartbeatUntil;
    private static long nextHeartbeatTick;
    /** 原版监守者平静时的心跳间隔（40t = 2s）。 */
    private static final long HEARTBEAT_INTERVAL_TICKS = 40L;

    private static final class Session {
        UUID playerId;
        Kind kind;
        long startTick;
        long endTick;
        boolean blackNow;
    }

    /** 深暗之域：目标 = 存活、非旁观、且不属于杀手阵营的玩家。 */
    public static void startDeepDark(ServerPlayer warden) {
        MinecraftServer server = warden.getServer();
        if (server == null) return;
        long now = now(server);
        for (ServerPlayer target : server.getPlayerList().getPlayers()) {
            if (target == warden || target.isSpectator() || !target.isAlive()) continue;
            if (WardenRuntime.isKillerTeamForWarden(target)) continue;
            // 3.4.46：决斗双方不受深暗之域影响（不铺黑幕、不给黑暗）。
            if (WesternCowboyComponent.isDuelActive(target.getUUID())) continue;
            // 3.4.43：叠加普通杀手熄灯同款「黑暗」效果 20s（不含失明，不显示图标）。
            target.addEffect(new MobEffectInstance(MobEffects.DARKNESS,
                    WardenConstants.DARKNESS_DURATION_TICKS, 0, false, false, false));
            startSession(target, Kind.DEEP_DARK, now, WardenConstants.DARKNESS_DURATION_TICKS);
        }
        // 3.4.43：全场关灯 20s（仅关灯；不调用 playBlackoutSound，避免附带失明）。
        SREWorldBlackoutComponent.getInstance(warden.serverLevel())
                .triggerBlackout(false, WardenConstants.DARKNESS_DURATION_TICKS);
        // 深暗之域也要有普通杀手熄灯同款音效；只播声音，不附带失明/额外黑暗。
        for (ServerPlayer target : server.getPlayerList().getPlayers()) {
            if (target.isSpectator() || !target.isAlive()) continue;
            target.playNotifySound(TMMSounds.AMBIENT_BLACKOUT, SoundSource.PLAYERS, 100.0F, 1.0F);
        }
        // 全场监守者心跳（原版「监守者在附近」音效）：立即一下，之后每 2s 一下。
        heartbeatUntil = Math.max(heartbeatUntil, now + WardenConstants.DARKNESS_DURATION_TICKS);
        WardenSounds.playGlobal(server, SoundEvents.WARDEN_HEARTBEAT, SoundSource.HOSTILE, 1.5F, 1.0F);
        nextHeartbeatTick = now + HEARTBEAT_INTERVAL_TICKS;
    }

    /**
     * 尖啸共鸣（3.4.8）：黑暗脉动 + 缓慢 V。
     *
     * <p>用户口径：
     * <ul>
     *   <li>不再强制全黑，改为原版「黑暗脉动」（{@link MobEffects#DARKNESS}），可隐约看见；</li>
     *   <li><b>队友（杀手阵营）完全不受黑暗影响</b>——不给黑暗效果；</li>
     *   <li>所有非监守者仍吃缓慢 V（与 3.4.4 之前的行为一致）；</li>
     *   <li>3.4.46：决斗中的双方跳过（不黑暗、不缓慢），并清掉可能在生效的黑幕。</li>
     * </ul>
     * 非队友若正处在深暗之域黑幕中，先结束该会话，否则纯黑会挡住演出。
     */
    public static void startResonance(ServerPlayer warden) {
        MinecraftServer server = warden.getServer();
        if (server == null) return;
        for (ServerPlayer target : server.getPlayerList().getPlayers()) {
            if (target == warden || target.isSpectator() || !target.isAlive()) continue;
            if (WesternCowboyComponent.isDuelActive(target.getUUID())) {
                clearFor(target);
                continue;
            }
            boolean teammate = WardenRuntime.isKillerTeamForWarden(target);
            if (!teammate) {
                // 黑暗脉动：保留隐约视野；先清掉可能正在生效的深暗之域全黑会话。
                clearFor(target);
                target.addEffect(new MobEffectInstance(MobEffects.DARKNESS,
                        WardenConstants.RESONANCE_TICKS, 0, false, false, true));
            }
            target.addEffect(new MobEffectInstance(
                    MobEffects.MOVEMENT_SLOWDOWN, WardenConstants.RESONANCE_TICKS, 4, false, false, true));
        }
    }

    private static void startSession(ServerPlayer target, Kind kind, long now, int durationTicks) {
        Session session = SESSIONS.get(target.getUUID());
        if (session != null && session.kind == Kind.RESONANCE && kind == Kind.DEEP_DARK) {
            return; // 共鸣优先，深暗之域不覆盖
        }
        if (session == null) {
            session = new Session();
            session.playerId = target.getUUID();
            SESSIONS.put(session.playerId, session);
        }
        session.kind = kind;
        session.startTick = now;
        session.endTick = now + durationTicks;
        session.blackNow = isBlackNow(session, now);
        sendVeil(target, session.blackNow);
    }

    public static void tick(MinecraftServer server) {
        long now = now(server);
        // 深暗之域全场心跳：与是否有会话无关（会话表只记录非队友，队友也该听到）。
        if (now >= nextHeartbeatTick && now < heartbeatUntil) {
            WardenSounds.playGlobal(server, SoundEvents.WARDEN_HEARTBEAT, SoundSource.HOSTILE, 1.5F, 1.0F);
            nextHeartbeatTick = now + HEARTBEAT_INTERVAL_TICKS;
        }
        if (SESSIONS.isEmpty()) return;
        Iterator<Map.Entry<UUID, Session>> iterator = SESSIONS.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<UUID, Session> entry = iterator.next();
            Session session = entry.getValue();
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            if (player == null) {
                iterator.remove();
                continue;
            }
            // 3.4.46：进入决斗 / 死亡 / 旁观 / 到期 → 立即结束（客户端收到 veil=false）。
            if (!player.isAlive() || player.isSpectator() || now >= session.endTick
                    || WesternCowboyComponent.isDuelActive(player.getUUID())) {
                sendVeil(player, false);
                iterator.remove();
                continue;
            }
            boolean black = isBlackNow(session, now);
            // 每 20t 无条件重发一次：客户端重连/丢包时也能恢复到正确状态。
            if (black != session.blackNow || now % 20L == 0L) {
                session.blackNow = black;
                sendVeil(player, black);
            }
        }
    }

    private static boolean isBlackNow(Session session, long now) {
        if (session.kind == Kind.RESONANCE) return true;
        long elapsed = Math.max(0L, now - session.startTick);
        return elapsed % WardenConstants.DARKNESS_STEP_TICKS < WardenConstants.DARKNESS_BLACK_TICKS;
    }

    private static void sendVeil(ServerPlayer player, boolean active) {
        if (player == null) return;
        try {
            ServerPlayNetworking.send(player, new WardenVeilPayload(active));
        } catch (Throwable ignored) {
            // 断线瞬间发送会抛：玩家马上会被移除，忽略即可。
        }
    }

    /** 结束某个玩家的黑暗会话并让客户端撤销全黑（死亡/回合结束/进入决斗）。 */
    public static void clearFor(ServerPlayer player) {
        if (player == null) return;
        Session session = SESSIONS.remove(player.getUUID());
        if (session != null) session.blackNow = false;
        sendVeil(player, false);
    }

    /** 共鸣结束：清掉共鸣会话并撤销全黑。 */
    public static void endResonance(MinecraftServer server) {
        if (server == null) return;
        Iterator<Map.Entry<UUID, Session>> iterator = SESSIONS.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<UUID, Session> entry = iterator.next();
            if (entry.getValue().kind != Kind.RESONANCE) continue;
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            if (player != null) sendVeil(player, false);
            iterator.remove();
        }
    }

    public static void restoreAll(MinecraftServer server) {
        if (server == null) return;
        for (Map.Entry<UUID, Session> entry : SESSIONS.entrySet()) {
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            if (player != null) sendVeil(player, false);
        }
        SESSIONS.clear();
        // 兜底：旧版本残留的「深暗之幕」物品（曾经占头盔栏）全部清掉。
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            sweepLegacyVeil(player);
        }
    }

    /**
     * 旧版本把深暗之幕当头盔装备；3.4.46 起改为纯客户端状态。
     * 玩家加入/回合结束时把背包里残留的 veil 物品清掉（不可获取物品，清掉必然安全）。
     */
    public static void sweepLegacyVeil(ServerPlayer player) {
        if (player == null) return;
        var inventory = player.getInventory();
        boolean removed = false;
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            if (inventory.getItem(i).is(WardenItems.WARDEN_VEIL)) {
                inventory.setItem(i, ItemStack.EMPTY);
                removed = true;
            }
        }
        if (removed) {
            player.containerMenu.broadcastChanges();
            sendVeil(player, false);
        }
    }

    public static boolean isInSession(UUID playerId) {
        return SESSIONS.containsKey(playerId);
    }

    private static long now(MinecraftServer server) {
        return server.overworld() == null ? 0L : server.overworld().getGameTime();
    }
}
