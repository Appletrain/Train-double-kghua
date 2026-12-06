package com.cowboymod.game;

import com.google.gson.JsonObject;
import com.kghua.npcai.NpcAiLog;
import com.kghua.npcai.data.NpcAiPaths;
import com.kghua.npcai.match.RoundIds;
import com.kghua.npcai.match.WinnerSides;
import com.kghua.npcai.webbridge.WebBridge;
import io.wifi.starrailexpress.cca.ParticipationComponent;
import io.wifi.starrailexpress.cca.SREGameRoundEndComponent;
import io.wifi.starrailexpress.cca.SREGameWorldComponent;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.*;

/** K币完成上报：按世界保存真实参赛快照，业务 ACK 前保留持久事件。 */
public final class KRewardReporter {
    private static final class MatchState {
        final Set<UUID> expected = new HashSet<>();
        final Map<UUID, String> active = new LinkedHashMap<>();
    }
    // All accesses occur on server lifecycle/game/network event threads (the server main thread).
    private static final Map<ServerLevel, MatchState> MATCHES = new IdentityHashMap<>();
    private static final Map<String, KRewardQueue.Entry> RETRY = new LinkedHashMap<>();
    static { NpcAiPaths.registerResetHook(() -> {
        if (!RETRY.isEmpty()) NpcAiLog.LOGGER.error(
            "[K币] 世界解绑仍有 {} 条未能落盘的局终事件；先前错误日志必须人工核对", RETRY.size());
        MATCHES.clear();
        RETRY.clear();
    }); }
    private KRewardReporter() {}

    public static void register() {
        io.wifi.starrailexpress.event.OnGameInitialized.EVENT.register(world -> {
            if (world instanceof ServerLevel sl) {
                MATCHES.remove(sl);
                RoundIds.resetRound(world);
            }
        });
        io.wifi.starrailexpress.event.OnGameStarted.EVENT.register(world -> {
            if (!(world instanceof ServerLevel sl)) return;
            MatchState state = new MatchState();
            MATCHES.put(sl, state);
            RoundIds.forRound(world);
            snapshotParticipants(sl, state);
            NpcAiLog.LOGGER.info("[K币] 游戏开始，参赛者 {} 人：{}",
                state.active.size(), String.join(",", state.active.values()));
            JsonObject ev = new JsonObject(), body = new JsonObject(), data = new JsonObject();
            ev.addProperty("type", "event");
            body.addProperty("type", "game.start");
            data.addProperty("players", state.active.size());
            body.add("data", data);
            ev.add("event", body);
            if (!WebBridge.sendReliable(ev)) {
                NpcAiLog.LOGGER.warn("[K币] 网站未连接，game.start 丢弃（本轮下注不截止）");
            }
        });
        io.wifi.starrailexpress.event.OnGameTrueStarted.EVENT.register(world -> {
            if (world instanceof ServerLevel sl) {
                MatchState state = MATCHES.get(sl);
                if (state != null) snapshotParticipants(sl, state);
            }
        });
        WebBridge.addOnReady(KRewardQueue::flush);
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (server.getTickCount() % 100 != 0) return;
            int count = 0;
            for (KRewardQueue.Entry entry : List.copyOf(RETRY.values())) {
                if (count++ >= 4) break;
                RETRY.remove(entry.roundId());
                if (!KRewardQueue.enqueue(entry.roundId(), entry.winner(), entry.players()))
                    RETRY.put(entry.roundId(), entry);
            }
        });
        io.wifi.starrailexpress.event.OnGameEnd.EVENT.register((world, ignored) -> {
            if (!(world instanceof ServerLevel sl)) return;
            MatchState state = MATCHES.remove(sl);
            if (state == null) return;
            List<String> players = new ArrayList<>();
            for (var entry : state.active.entrySet()) {
                ServerPlayer player = sl.getServer().getPlayerList().getPlayer(entry.getKey());
                if (player != null && player.level() == sl) players.add(player.getGameProfile().getName());
            }
            if (players.isEmpty()) return;
            String roundId = RoundIds.forRound(world);
            String winner = null;
            try {
                SREGameRoundEndComponent roundEnd = SREGameRoundEndComponent.KEY.get(world);
                winner = WinnerSides.predictWinner(roundEnd != null ? roundEnd.getWinStatus() : null);
            } catch (Throwable t) {
                NpcAiLog.LOGGER.warn("[K币] 读取获胜阵营失败，本次上报不带 winner（网站按结果未知退款）", t);
            }
            if (KRewardQueue.enqueue(roundId, winner, players)) {
                NpcAiLog.LOGGER.info("[K币] 游戏结束 {}：已持久入队 {} 人，等待网站业务确认", roundId, players.size());
            } else {
                RETRY.put(roundId, new KRewardQueue.Entry(roundId, winner, List.copyOf(players)));
                NpcAiLog.LOGGER.error("[K币] 游戏结束 {} 未能持久入队，已保留内存重试但重启不保证；需人工核对，winner={}，参与者={}",
                    roundId, winner, String.join(",", players));
            }
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            UUID id = handler.getPlayer().getUUID();
            MATCHES.values().forEach(state -> state.active.remove(id));
        });
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayer joining = handler.getPlayer();
            MatchState state = MATCHES.get(joining.serverLevel());
            if (state != null && state.expected.contains(joining.getUUID())) {
                state.active.put(joining.getUUID(), joining.getGameProfile().getName());
            }
        });
        net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents.AFTER_PLAYER_CHANGE_WORLD.register(
            (player, origin, destination) -> {
                MatchState previous = MATCHES.get(origin);
                if (previous != null) previous.active.remove(player.getUUID());
                MatchState next = MATCHES.get(destination);
                if (next != null && next.expected.contains(player.getUUID()))
                    next.active.put(player.getUUID(), player.getGameProfile().getName());
            });
    }

    private static void snapshotParticipants(ServerLevel sl, MatchState state) {
        Set<UUID> expected = new HashSet<>();
        Map<UUID, String> active = new LinkedHashMap<>();
        try {
            ParticipationComponent participation = ParticipationComponent.KEY.get(sl);
            SREGameWorldComponent game = SREGameWorldComponent.KEY.get(sl);
            if (participation == null || game == null) throw new IllegalStateException("Missing participation authority");
            for (ServerPlayer player : sl.players()) {
                // No non-spectator fallback: missing roles are not proof of participation.
                if (participation.isParticipating(player) && game.getRole(player) != null) {
                    expected.add(player.getUUID());
                    active.put(player.getUUID(), player.getGameProfile().getName());
                }
            }
        } catch (Throwable t) {
            expected.clear();
            active.clear();
            NpcAiLog.LOGGER.warn("[K币] 无法确认本局参赛名单，按安全策略不发放完成奖励", t);
        }
        state.expected.clear();
        state.expected.addAll(expected);
        state.active.clear();
        state.active.putAll(active);
    }
}
