package com.cowboymod.warden;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 声音账本：记录「谁在什么时候发出过声音」。
 *
 * 声音集合（用户 2026-10-18 最终口径，方案 §0.1-13）：
 * 走路/跑步的地面移动脚步（不含潜行）、挥手（攻击/手臂）、使用物品、受伤、语音。
 * 不含环境音/方块音。
 *
 * 同一玩家无论同时发出多少种声音都只算一个来源（Map 天然去重）。
 * 时间基准统一为 {@code ServerLevel#getGameTime()}。
 */
public final class WardenSoundLedger {
    private WardenSoundLedger() {}

    // 语音包的 markVoice 由 SVC 的 Server$ProcessThread 调用（非服务端主线程），
    // 与服务端 tick 的读写/清理并发 → 所有 map 必须线程安全。
    /** 最近一次「有声音」的 gameTime */
    private static final Map<UUID, Long> LAST_SOUND = new ConcurrentHashMap<>();
    /** 语音持续到（gameTime）；SVC 语音包不是每 tick 都来，留 10t 尾巴 */
    private static final Map<UUID, Long> VOICE_UNTIL = new ConcurrentHashMap<>();
    /** 最近一次「实际」语音包 tick（不含尾巴；事件波纹用） */
    private static final Map<UUID, Long> LAST_VOICE = new ConcurrentHashMap<>();
    /** 上次计入挥手声音的玩家 tickCount，避免挥手动画持续 6t 被重复计入 */
    private static final Map<UUID, Integer> LAST_SWING_TICK = new ConcurrentHashMap<>();
    /** 上一 tick 的脚底位置（服务端 getDeltaMovement 不可靠，用位置差判定脚步） */
    private static final Map<UUID, Vec3> LAST_POS = new ConcurrentHashMap<>();

    private static final long VOICE_TAIL_TICKS = 10L;

    /** 每个服务端 tick 调用：扫描普适声音来源（脚步/挥手/使用物品）。 */
    public static void tick(MinecraftServer server) {
        long now = WardenSoundLedger.now(server);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.isSpectator() || !player.isAlive()) continue;
            boolean sound = false;

            // 1) 地面移动脚步：走路/跑步都算，潜行移动不算。
            // 服务端 getDeltaMovement() 可能是 0/陈旧值，这里用上一 tick 的位置差。
            Vec3 pos = player.position();
            Vec3 prev = LAST_POS.put(player.getUUID(), pos);
            if (prev != null && player.onGround() && !player.isShiftKeyDown() && !player.isPassenger()) {
                double dx = pos.x - prev.x;
                double dz = pos.z - prev.z;
                double distSqr = dx * dx + dz * dz;
                // >0.05 格/tick 才算走动；>2 格/tick 视为传送，忽略
                if (distSqr > 0.0025D && distSqr < 4.0D) {
                    sound = true;
                }
            }

            // 2) 挥手（攻击/手臂/空挥）
            if (player.swinging && player.swingTime <= 1) {
                Integer last = LAST_SWING_TICK.get(player.getUUID());
                if (last == null || last.intValue() != player.tickCount) {
                    LAST_SWING_TICK.put(player.getUUID(), player.tickCount);
                    sound = true;
                }
            }

            // 3) 使用物品（蓄力/进食/喝药等持续动作）
            if (player.isUsingItem()) sound = true;

            if (sound) LAST_SOUND.put(player.getUUID(), now);
        }

        // 过期清理（保留 20s 余量，足够任何窗口读取）
        LAST_SOUND.values().removeIf(tick -> tick < now - 400L);
        VOICE_UNTIL.values().removeIf(tick -> tick < now - 400L);
        LAST_VOICE.values().removeIf(tick -> tick < now - 400L);
    }

    public static void mark(Player player) {
        if (player == null) return;
        LAST_SOUND.put(player.getUUID(), player.level().getGameTime());
    }

    public static void markSwing(Player player) {
        mark(player);
    }

    public static void markVoice(ServerPlayer player) {
        if (player == null) return;
        long now = player.level().getGameTime();
        LAST_VOICE.put(player.getUUID(), now);
        VOICE_UNTIL.put(player.getUUID(), now + VOICE_TAIL_TICKS);
    }

    /** 最近一次有效声音的 gameTime；从未发声返回 -1。语音持续期内视作「一直在发声」。 */
    public static long lastActiveTick(UUID playerId, long now) {
        if (playerId == null) return -1L;
        long last = -1L;
        Long lastSound = LAST_SOUND.get(playerId);
        if (lastSound != null) last = lastSound;
        Long voice = VOICE_UNTIL.get(playerId);
        if (voice != null && voice >= now && voice > last) last = now;
        return last;
    }

    /**
     * 最近一次「实际」声音事件的 gameTime（语音用真实收包 tick，不含 10t 尾巴）；
     * 从未发声返回 -1。事件波纹（{@code WardenRippleService}）专用。
     */
    public static long lastSoundTick(UUID playerId) {
        if (playerId == null) return -1L;
        long last = -1L;
        Long sound = LAST_SOUND.get(playerId);
        if (sound != null) last = sound;
        Long voice = LAST_VOICE.get(playerId);
        if (voice != null && voice > last) last = voice;
        return last;
    }

    /**
     * 统计 center 半径内、最近 windowTicks 内发过声音的存活玩家数量。
     *
     * @param exclude 排除的玩家（监守者本人：尖啸体充能不包含本体声音）
     */
    public static int countSources(ServerLevel level, Vec3 center, double radius, int windowTicks, UUID exclude) {
        if (level == null || center == null || radius <= 0.0D) return 0;
        long now = level.getGameTime();
        double radiusSqr = radius * radius;
        int count = 0;
        List<ServerPlayer> players = new ArrayList<>(level.players());
        for (ServerPlayer player : players) {
            if (player.isSpectator() || !player.isAlive()) continue;
            if (exclude != null && exclude.equals(player.getUUID())) continue;
            long last = lastActiveTick(player.getUUID(), now);
            if (last < 0L || now - last > windowTicks) continue;
            if (WardenConstants.chest(player).distanceToSqr(center) <= radiusSqr) count++;
        }
        return count;
    }

    public static void clearPlayer(UUID playerId) {
        if (playerId == null) return;
        LAST_SOUND.remove(playerId);
        VOICE_UNTIL.remove(playerId);
        LAST_VOICE.remove(playerId);
        LAST_SWING_TICK.remove(playerId);
        LAST_POS.remove(playerId);
    }

    public static void clear() {
        LAST_SOUND.clear();
        VOICE_UNTIL.clear();
        LAST_VOICE.clear();
        LAST_SWING_TICK.clear();
        LAST_POS.clear();
    }

    private static long now(MinecraftServer server) {
        if (server == null || server.overworld() == null) return 0L;
        return server.overworld().getGameTime();
    }
}
