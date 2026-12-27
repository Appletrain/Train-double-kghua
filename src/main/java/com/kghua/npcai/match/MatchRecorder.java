package com.kghua.npcai.match;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.kghua.npcai.NpcAiLog;
import com.kghua.npcai.data.NpcAiPaths;
import com.kghua.npcai.webbridge.WebBridge;
import com.kghua.npcai.webbridge.WebConfig;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import io.wifi.starrailexpress.api.SRERole;
import io.wifi.starrailexpress.api.SREGameModes;
import io.wifi.starrailexpress.cca.SREGameRoundEndComponent;
import io.wifi.starrailexpress.cca.SREGameWorldComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * 战绩采集（3.2.5 / W4）：对白名单 SRE 模式（谋杀 murder + 职业轮选 role_rotation）逐局记录
 * 名单/阵营/击杀/死亡/技能/护盾 → 局终定稿 → game.match 上报网站（match_* 三表）。
 *
 * <p>关键时序（SRE GameUtils.finalizeGame 实测调用链）：
 * {@code :1112 gameMode.finalizeGame → :1113 OnGameEnd.EVENT（本类钩子）→ :1120 recordWinStats
 * （权威 per-player 胜负写入 roundEnd.players 的 hasWin）→ :1148 CustomWinnerPlayers.clear
 * → :1151 clearRoleMap}。因此：OnGameEnd 时刻立刻快照角色/名单/胜方状态（roleMap 尚在），
 * 权威 hasWin 则挂到 {@code ServerTickEvents.END_SERVER_TICK} 再读（此刻 recordWinStats 已跑完；
 * 同一 tick 内不可能开新局，数据必然是本局的）。
 *
 * <p>事件选型（全部实读 SRE 源码钉死）：
 * <ul>
 *   <li>击杀/死亡——用 {@code OnPlayerDeathWithKiller}（确认真实死亡 + 击杀者一步到位，
 *       在 allowDeath 判定通过后触发）；不用 OnPlayerKilledPlayer（那是判定前的「击杀尝试」，
 *       可能被技能/护盾救下不算击杀）。</li>
 *   <li>技能——用 {@code OnPlayerUsedSkill}（各职业 skill 组件统一入口；链式事件，
 *       任一 listener 返回 true 即消费——采集者必须 return false）。</li>
 *   <li>护盾——{@code OnShieldBroken}（victim 被 killer 击破护盾）。</li>
 * </ul>
 * 全部回调 try/catch 兜底：采集失败绝不打断对局本身。
 *
 * <p>上报可靠性：MatchUploadQueue 磁盘队列（先落盘再发送，收到网站 game.matchAck 才移除）。
 */
public final class MatchRecorder {

    /** 按世界隔离的本局草稿；缺省为非白名单模式或局间（回调全在服务器主线程）。 */
    private static final Map<ServerLevel, MatchRoundDraft> DRAFTS = new IdentityHashMap<>();

    /** 按世界隔离的已快照、等 END_SERVER_TICK 定稿的局（3.4.28）。 */
    private static final Map<ServerLevel, PendingFinalize> PENDING_FINALIZES = new IdentityHashMap<>();

    static {
        NpcAiPaths.registerResetHook(() -> {
            DRAFTS.clear();
            PENDING_FINALIZES.clear();
        });
    }

    private record PendingFinalize(MatchRoundDraft draft, SREGameRoundEndComponent roundEnd,
                                   String winnerSide, String customWinner, long endedAt) {}

    private MatchRecorder() {}

    public static void register() {
        // 重连就绪 → 补发磁盘队列中未确认的战绩（round_id 幂等）
        WebBridge.addOnReady(MatchUploadQueue::flush);
        // 局末定稿驱动器：END_SERVER_TICK 必然晚于本 tick 的 finalizeGame（含 recordWinStats）
        ServerTickEvents.END_SERVER_TICK.register(MatchRecorder::onEndServerTick);
        // 上游 Mike 局内记录桥缓存刷新（12-17，只读 MatchRecordStore；与本站上报互不干扰）
        ServerTickEvents.END_SERVER_TICK.register(MatchRecordBridge::tick);
        // 双服对局来源标记（3.5.4 / 3.5.6 修复）：挂到 SRE ALLOCATE_ID（开局/新建 ID 阶段），
        // 让 3D 回放与文字战绩从一开始共用带 ac01c0de/ac02c0de 前缀的同一个 UUID，
        // 不再在 BEFORE_STORE 阶段覆写 habitrain-core 已绑定好的回放 roundId。
        try {
            io.wifi.starrailexpress.contract.record.MatchRecordStorageSpi.ALLOCATE_ID.register(
                (world, fallback) -> MatchOrigin.tagMatchId(fallback));
        } catch (Throwable t) {
            NpcAiLog.LOGGER.warn("[战绩] 无法注册对局来源标记（上游缺少 MatchRecordStorageSpi.ALLOCATE_ID）：{}", t.toString());
        }

        // 游戏初始化（早于游戏状态 ACTIVE）：按世界清上一局泄漏草稿
        io.wifi.starrailexpress.event.OnGameInitialized.EVENT.register(world -> {
            try {
                if (world instanceof ServerLevel sl) {
                    DRAFTS.remove(sl);
                    PENDING_FINALIZES.remove(sl);
                }
            } catch (Throwable ignored) {
            }
        });

        // 游戏开始（角色已分配）：白名单模式才为该世界建草稿
        io.wifi.starrailexpress.event.OnGameStarted.EVENT.register(world -> {
            if (!(world instanceof ServerLevel sl)) return;
            try {
                onGameStarted(sl);
            } catch (Throwable t) {
                NpcAiLog.LOGGER.error("[战绩] 开局建草稿失败（本局不采集）", t);
                DRAFTS.remove(sl);
                PENDING_FINALIZES.remove(sl);
            }
        });

        // 安全时间结束（正式开打）：刷新角色快照——职业轮选在角色选择完成后才最终分配
        io.wifi.starrailexpress.event.OnGameTrueStarted.EVENT.register(world -> {
            try {
                if (world instanceof ServerLevel sl) {
                    MatchRoundDraft d = DRAFTS.get(sl);
                    if (d != null) refreshPlayers(sl, d);
                }
            } catch (Throwable t) {
                NpcAiLog.LOGGER.warn("[战绩] 正式开局角色快照刷新失败", t);
            }
        });

        // 局末（recordWinStats 之前、roleMap 清除之前）：按世界快照 + 挂到本 tick 末定稿
        io.wifi.starrailexpress.event.OnGameEnd.EVENT.register((world, gameComponent) -> {
            if (!(world instanceof ServerLevel sl)) return;
            try {
                onGameEnd(sl);
            } catch (Throwable t) {
                NpcAiLog.LOGGER.error("[战绩] 局末定稿失败（本局放弃上报）", t);
                DRAFTS.remove(sl);
            }
        });

        // 确认死亡（带击杀者）：killer 可空（如摔死/毒死）。killer==victim 时不算击杀
        io.wifi.starrailexpress.event.OnPlayerDeathWithKiller.EVENT.register((victim, killer, deathReason) -> {
            try {
                onDeath(victim, killer, deathReason);
            } catch (Throwable ignored) {
            }
        });

        // 角色技能使用；链式事件——采集者必须返回 false（true 会消费并中止后续处理）
        io.wifi.starrailexpress.event.OnPlayerUsedSkill.EVENT.register(player -> {
            try {
                onSkill(player);
            } catch (Throwable ignored) {
            }
            return false;
        });

        // 护盾被击破
        io.wifi.starrailexpress.event.OnShieldBroken.EVENT.register((victim, killer) -> {
            try {
                onShield(victim, killer);
            } catch (Throwable ignored) {
            }
        });
    }

    // ---- 开局 / 局末 ----

    private static void onGameStarted(ServerLevel world) {
        String shortMode = shortModeOf(world);
        if (shortMode == null) {
            DRAFTS.remove(world); // 非白名单模式：该世界不采集
            PENDING_FINALIZES.remove(world);
            return;
        }
        MatchRoundDraft d = new MatchRoundDraft();
        d.roundId = RoundIds.forRound(world);
        d.modeShort = shortMode;
        PENDING_FINALIZES.remove(world); // 新局开始：该世界上局若还没定稿（异常路径）直接丢弃，绝不串局
        try {
            SREGameWorldComponent comp = SREGameWorldComponent.KEY.get(world);
            if (comp != null && comp.gameMode != null && comp.gameMode.identifier != null) {
                d.modeId = comp.gameMode.identifier.toString();
            }
        } catch (Throwable ignored) {
        }
        d.startedAt = System.currentTimeMillis();
        refreshPlayers(world, d);
        DRAFTS.put(world, d);
        NpcAiLog.LOGGER.info("[战绩] 开局采集 {}（{}，{} 名玩家）", shortMode, d.modeId, d.players.size());
    }

    private static void onGameEnd(ServerLevel world) {
        MatchRoundDraft d = DRAFTS.remove(world);
        if (d == null) return;
        // 角色快照以局末为准（roleMap 在 finalizeGame 后段才清，此刻仍可读）
        try {
            refreshPlayers(world, d);
        } catch (Throwable ignored) {
        }
        // 胜方状态（与本局名册同一次 setRoundEndData 写入，此刻已是本局数据）
        String winnerSide = "none";
        String customWinner = "";
        SREGameRoundEndComponent roundEnd = null;
        try {
            roundEnd = SREGameRoundEndComponent.KEY.get(world);
            winnerSide = WinnerSides.of(roundEnd.getWinStatus());
            if (roundEnd.CustomWinnerID != null && !roundEnd.CustomWinnerID.isEmpty()) {
                customWinner = roundEnd.CustomWinnerID;
            }
        } catch (Throwable t) {
            NpcAiLog.LOGGER.warn("[战绩] 读取胜方状态失败（按 none 处理）", t);
        }
        // The ID was allocated at start and is shared with game.end, not regenerated here.
        final long endedAt = System.currentTimeMillis();
        if (world.getServer() == null) return;
        // 定稿必须晚于 recordWinStats（它在 OnGameEnd 之后、同一次 finalizeGame 里才把权威
        // hasWin 写进 roundEnd.players）。END_SERVER_TICK 无论 OnGameEnd 在 tick 里还是任务队列里
        // 触发都必然晚于本 tick 的 finalizeGame。
        PENDING_FINALIZES.put(world, new PendingFinalize(d, roundEnd, winnerSide, customWinner, endedAt));
        NpcAiLog.LOGGER.info("[战绩] 局末 {}（{}）：胜方 {}，{} 名玩家，{} 事件，待本 tick 结束定稿",
            d.roundId, d.modeShort, winnerSide, d.players.size(), d.events.size());
    }

    /** END_SERVER_TICK：本 tick 的 finalizeGame 已全部跑完（recordWinStats 已写权威 hasWin）→ 按世界逐一队列化定稿。 */
    private static void onEndServerTick(MinecraftServer server) {
        if (PENDING_FINALIZES.isEmpty()) return;
        List<PendingFinalize> batch = List.copyOf(PENDING_FINALIZES.values());
        PENDING_FINALIZES.clear();
        for (PendingFinalize p : batch) {
            try {
                finalizeAndEnqueue(p.draft(), p.roundEnd(), p.winnerSide(), p.customWinner(), p.endedAt());
            } catch (Throwable t) {
                NpcAiLog.LOGGER.error("[战绩] 定稿失败（本局放弃上报）", t);
            }
        }
    }

    /** 下一 tick 执行：读权威 won → 序列化 → 入磁盘队列 */
    private static void finalizeAndEnqueue(MatchRoundDraft d, SREGameRoundEndComponent roundEnd,
                                           String winnerSide, String customWinner, long endedAt) {
        try {
            if (d.players.isEmpty()) {
                NpcAiLog.LOGGER.info("[战绩] {}（{}）无玩家记录，放弃上报", d.roundId, d.modeShort);
                return;
            }
            // 名册可用性检查：本局 setRoundEndData 写入的 roundEnd.players 与我们的局末快照来自
            // 同一 tick 的同一批 world.players()，UUID 应完全对得上；对不上（理论上仅剩跨局陈旧
            // 名册）→ 整体放弃读 won（全部按未获胜），绝不把上一局的胜负标到本局头上
            boolean rosterSane = false;
            if (roundEnd != null && !roundEnd.players.isEmpty()) {
                rosterSane = true;
                for (SREGameRoundEndComponent.RoundEndData rd : roundEnd.players) {
                    if (rd.player() == null || !d.players.containsKey(rd.player().getId().toString())) {
                        rosterSane = false;
                        break;
                    }
                }
            }
            JsonObject data = new JsonObject();
            data.addProperty("roundId", d.roundId);
            data.addProperty("serverId", WebConfig.serverId());
            data.addProperty("mode", d.modeShort);
            data.addProperty("modeId", d.modeId);
            data.addProperty("startedAt", d.startedAt);
            data.addProperty("endedAt", endedAt);
            data.addProperty("durationMs", Math.max(0L, endedAt - d.startedAt));
            data.addProperty("winnerSide", winnerSide);
            if (!customWinner.isEmpty()) data.addProperty("customWinner", customWinner);

            JsonArray players = new JsonArray();
            for (MatchRoundDraft.PlayerSnap snap : d.players.values()) {
                JsonObject p = new JsonObject();
                p.addProperty("gameId", snap.name());
                p.addProperty("role", snap.roleId());
                p.addProperty("side", snap.side());
                p.addProperty("kills", d.killsByName.getOrDefault(snap.name(), 0));
                p.addProperty("deaths", d.deathsByName.getOrDefault(snap.name(), 0));
                boolean won = false, wasDead = false;
                if (rosterSane) {
                    for (SREGameRoundEndComponent.RoundEndData rd : roundEnd.players) {
                        if (rd.player() != null && rd.player().getId().toString().equals(snap.uuid())) {
                            won = rd.hasWin();
                            wasDead = rd.wasDead();
                            break;
                        }
                    }
                }
                p.addProperty("won", won);
                p.addProperty("wasDead", wasDead);
                players.add(p);
            }
            data.add("players", players);

            JsonArray events = new JsonArray();
            for (MatchRoundDraft.Event e : d.events) {
                JsonObject o = new JsonObject();
                o.addProperty("ts", e.ts());
                o.addProperty("kind", e.kind());
                o.addProperty("actor", e.actor());
                o.addProperty("target", e.target());
                o.addProperty("detail", e.detail());
                events.add(o);
            }
            data.add("events", events);
            if (d.truncated) data.addProperty("truncated", true);

            MatchUploadQueue.enqueue(data);
            NpcAiLog.LOGGER.info("[战绩] {} 定稿上报：{} 名玩家、{} 事件{}",
                d.roundId, players.size(), events.size(), d.truncated ? "（超限截断）" : "");
        } catch (Throwable t) {
            NpcAiLog.LOGGER.error("[战绩] 定稿入队失败（本局放弃上报）", t);
        }
    }

    // ---- 局内事件 ----

    private static void onDeath(Player victim, Player killer, ResourceLocation deathReason) {
        if (!(victim instanceof ServerPlayer sv)) return;
        MatchRoundDraft d = DRAFTS.get(sv.serverLevel());
        if (d == null) return;
        String victimName = nameOf(sv);
        if (victimName.isEmpty()) return;
        touchPlayer(d, sv);
        String reason = deathReason != null ? deathReason.toString() : "";
        d.addEvent(now(d), "death", victimName, "", reason);
        d.deathsByName.merge(victimName, 1, Integer::sum);
        if (killer instanceof ServerPlayer sk && sk != sv && sk.serverLevel() == sv.serverLevel()) {
            String killerName = nameOf(sk);
            if (!killerName.isEmpty()) {
                touchPlayer(d, sk);
                d.addEvent(now(d), "kill", killerName, victimName, reason);
                d.killsByName.merge(killerName, 1, Integer::sum);
            }
        }
    }

    private static void onSkill(ServerPlayer player) {
        if (player == null) return;
        MatchRoundDraft d = DRAFTS.get(player.serverLevel());
        if (d == null) return;
        String name = player.getGameProfile().getName();
        if (name.isEmpty()) return;
        touchPlayer(d, player);
        String roleId = "";
        try {
            SREGameWorldComponent comp = SREGameWorldComponent.KEY.get(player.level());
            SRERole role = comp != null ? comp.getRole(player) : null;
            if (role != null && role.identifier() != null) roleId = role.identifier().toString();
        } catch (Throwable ignored) {
        }
        d.addEvent(now(d), "skill", name, "", roleId);
    }

    private static void onShield(Player victim, Player killer) {
        if (!(victim instanceof ServerPlayer sv) || !(killer instanceof ServerPlayer sk)) return;
        if (sk.serverLevel() != sv.serverLevel()) return;
        MatchRoundDraft d = DRAFTS.get(sv.serverLevel());
        if (d == null) return;
        touchPlayer(d, sv);
        touchPlayer(d, sk);
        d.addEvent(now(d), "shield", nameOf(sk), nameOf(sv), "");
    }

    // ---- 工具 ----

    private static long now(MatchRoundDraft d) {
        return Math.max(0L, System.currentTimeMillis() - d.startedAt);
    }

    private static String nameOf(Player p) {
        if (p instanceof ServerPlayer sp) return sp.getGameProfile().getName();
        return p.getName() != null ? p.getName().getString() : "";
    }

    /** 未知/中途加入的玩家补一条快照（含当前角色阵营）；已知则跳过 */
    private static void touchPlayer(MatchRoundDraft d, Player p) {
        try {
            if (!(p instanceof ServerPlayer sp)) return;
            String uuid = sp.getUUID().toString();
            if (d.players.containsKey(uuid)) return;
            SREGameWorldComponent comp = SREGameWorldComponent.KEY.get(sp.level());
            SRERole role = comp != null ? comp.getRole(sp) : null;
            if (role == null || role.identifier() == null) return; // 未分配角色者不入名单（防幽灵未知角色）
            d.players.put(uuid, new MatchRoundDraft.PlayerSnap(
                uuid, sp.getGameProfile().getName(), roleIdOf(role), sideOf(role)));
        } catch (Throwable ignored) {
        }
    }

    /** 刷新在线玩家快照（离线玩家保留最后已知快照） */
    private static void refreshPlayers(ServerLevel world, MatchRoundDraft d) {
        SREGameWorldComponent comp = null;
        try {
            comp = SREGameWorldComponent.KEY.get(world);
        } catch (Throwable ignored) {
        }
        for (ServerPlayer p : world.players()) {
            try {
                SRERole role = comp != null ? comp.getRole(p) : null;
                // 12-17 幽灵对局修复：只快照真正分配了角色的玩家；旁观/未分配/大厅玩家（role=null）
                // 绝不写进名单，否则旧版会生成 role='' side='unknown' 的未知角色行。
                if (role == null || role.identifier() == null) continue;
                d.players.put(p.getUUID().toString(), new MatchRoundDraft.PlayerSnap(
                    p.getUUID().toString(), p.getGameProfile().getName(), roleIdOf(role), sideOf(role)));
            } catch (Throwable ignored) {
                // 单个玩家解析失败跳过
            }
        }
    }

    private static String roleIdOf(SRERole role) {
        try {
            return role != null && role.identifier() != null ? role.identifier().toString() : "";
        } catch (Throwable t) {
            return "";
        }
    }

    /** 阵营归类：中立（含"对杀手中立"）/ 杀手 / 好人；拿不到角色 → unknown */
    private static String sideOf(SRERole role) {
        if (role == null) return "unknown";
        try {
            if (role.isNeutrals() || role.isNeutralForKiller()) return "neutral";
            if (role.canUseKiller()) return "killer";
            return "good";
        } catch (Throwable t) {
            return "unknown";
        }
    }

    /** 模式白名单（与 09-09 小脑观察同口径）：谋杀 / 职业轮选；其余返回 null（不采集） */
    private static String shortModeOf(ServerLevel world) {
        try {
            SREGameWorldComponent comp = SREGameWorldComponent.KEY.get(world);
            if (comp == null || comp.gameMode == null || comp.gameMode.identifier == null) return null;
            if (comp.gameMode.identifier.equals(SREGameModes.MURDER_ID)) return "murder";
        } catch (Throwable ignored) {
        }
        return null;
    }

    // 胜方阵营映射（3.2.6 起）：抽到 WinnerSides.of 共享——K币/预测上报（KRewardReporter）
    // 同用这一份，防两处口径漂移
}
