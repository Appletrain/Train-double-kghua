package com.kghua.npcai.server;

import com.kghua.npcai.data.CerebellumStorage;
import com.kghua.npcai.network.ExportCerebellumPacket;
import com.kghua.npcai.network.ExportResultPacket;
import com.kghua.npcai.network.SaveCerebellumSettingsPacket;
import com.kghua.npcai.network.SyncCerebellumSettingsPacket;
import com.kghua.npcai.webbridge.OfflineUuid;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import static com.kghua.npcai.NpcAiMod.LOGGER;
import static com.kghua.npcai.NpcAiMod.isNpcAdminOrOp;

public final class CerebellumService {
    private CerebellumService() {}

    public static void register() {
        // 导出小脑榜为md文档
        ServerPlayNetworking.registerGlobalReceiver(ExportCerebellumPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                if (!isNpcAdminOrOp(player)) {
                    player.sendSystemMessage(Component.literal("§c无权限导出小脑榜"));
                    return;
                }
                try {
                    Map<UUID, Integer> deathCounts = CerebellumStorage.getAllCounts();
                    Map<UUID, Integer> punishmentCounts = CerebellumStorage.getAllPunishmentCounts();
                    Map<UUID, Integer> pendingCounts = CerebellumStorage.getAllPendingCounts();
                    Set<UUID> allUuids = new HashSet<>();
                    allUuids.addAll(deathCounts.keySet());
                    allUuids.addAll(punishmentCounts.keySet());
                    allUuids.addAll(pendingCounts.keySet());

                    // 玩家名
                    Map<UUID, String> nameMap = new HashMap<>();
                    for (ServerPlayer p : context.server().getPlayerList().getPlayers()) {
                        nameMap.put(p.getUUID(), p.getName().getString());
                    }
                    try {
                        for (var holder : context.server().getScoreboard().getTrackedPlayers()) {
                            String hn = holder.getScoreboardName();
                            if (hn == null || hn.isEmpty()) continue;
                            var profileOpt = context.server().getProfileCache().get(hn);
                            if (profileOpt.isPresent()) {
                                nameMap.putIfAbsent(profileOpt.get().getId(), hn);
                            }
                        }
                    } catch (Exception ignored) {
                    }

                    // 排序：惩罚降序 → 当前降序
                    List<UUID> sorted = new ArrayList<>(allUuids);
                    sorted.sort((a, b) -> {
                        int cmp = Integer.compare(punishmentCounts.getOrDefault(b, 0), punishmentCounts.getOrDefault(a, 0));
                        if (cmp != 0) return cmp;
                        return Integer.compare(deathCounts.getOrDefault(b, 0), deathCounts.getOrDefault(a, 0));
                    });

                    int requiredDeaths = CerebellumStorage.getSettings().getRequiredDeaths();
                    StringBuilder sb = new StringBuilder();
                    sb.append("# 小脑榜\n\n");
                    sb.append("| 序号 | 玩家 | 小脑次数(").append(requiredDeaths).append("次) | 惩罚次数 | 待执行 |\n");
                    sb.append("|---|---|---|---|---|\n");
                    int idx = 1;
                    for (UUID uuid : sorted) {
                        String name = nameMap.getOrDefault(uuid, uuid.toString().substring(0, 8));
                        sb.append("| ").append(idx++).append(" | ").append(name)
                            .append(" | ").append(deathCounts.getOrDefault(uuid, 0))
                            .append(" | ").append(punishmentCounts.getOrDefault(uuid, 0))
                            .append(" | ").append(pendingCounts.getOrDefault(uuid, 0)).append(" |\n");
                    }

                    String fileName = java.time.LocalDateTime.now()
                        .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")) + ".md";
                    // 导出内容发回客户端，由客户端保存到本地游戏文件夹
                    ServerPlayNetworking.send(player, new ExportResultPacket("xiaonao", fileName, sb.toString()));
                    player.sendSystemMessage(Component.literal("§a小脑榜已导出：" + fileName));
                } catch (Exception e) {
                    LOGGER.error("Failed to export cerebellum", e);
                    player.sendSystemMessage(Component.literal("§c小脑榜导出失败"));
                }
            });
        });

        // 管理员保存小脑设置
        ServerPlayNetworking.registerGlobalReceiver(SaveCerebellumSettingsPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer admin = context.player();
                if (!isNpcAdminOrOp(admin)) {
                    admin.sendSystemMessage(Component.literal("§c无权限修改小脑设置"));
                    return;
                }
                CerebellumStorage.setSettings(payload.settings());
                LOGGER.info("小脑设置已保存：由 {} 修改 [诅咒={}, 高大={}, 晕血症={}, 纳税={}, 偏执={}, 沙哑={}, 次数阈值={}, 身份卡扣次数={}({}次)]",
                    context.player().getName().getString(),
                    payload.settings().isCursedEnabled(), payload.settings().isTallEnabled(),
                    payload.settings().isHemophobiaEnabled(), payload.settings().isTaxedEnabled(),
                    payload.settings().isParanoidEnabled(), payload.settings().isHoarseEnabled(),
                    payload.settings().getRequiredDeaths(),
                    payload.settings().isCardUsePenaltyEnabled(),
                    payload.settings().getCardUsePenaltyAmount());
                SyncCerebellumSettingsPacket sync = new SyncCerebellumSettingsPacket(
                    CerebellumStorage.getSettings(), buildCerebellumLeaderboard(context.server()), buildBeCerebellumed(context.server()));
                for (ServerPlayer p : context.server().getPlayerList().getPlayers()) {
                    ServerPlayNetworking.send(p, sync);
                }
            });
        });
    }

    private static String lastCerebellumDigest = "";

    static void reset() { lastCerebellumDigest = ""; }

    static void broadcastCerebellumIfChanged(MinecraftServer server) {
        try {
            var scoreboard = server.getScoreboard();
            var currentObj = scoreboard.getObjective("kgxnbang");
            var punishObj = scoreboard.getObjective("kgxnbang_punish");
            if (currentObj == null && punishObj == null) return;

            StringBuilder sb = new StringBuilder();
            for (var holder : scoreboard.getTrackedPlayers()) {
                String name = holder.getScoreboardName();
                if (name == null) continue;
                sb.append(name).append('=');
                try {
                    if (currentObj != null) sb.append(scoreboard.getOrCreatePlayerScore(holder, currentObj).get());
                } catch (Exception ignored) {
                }
                sb.append(',');
                try {
                    if (punishObj != null) sb.append(scoreboard.getOrCreatePlayerScore(holder, punishObj).get());
                } catch (Exception ignored) {
                }
                sb.append(';');
            }
            String digest = sb.toString();
            if (digest.equals(lastCerebellumDigest)) return;
            lastCerebellumDigest = digest;

            SyncCerebellumSettingsPacket sync = new SyncCerebellumSettingsPacket(
                CerebellumStorage.getSettings(), buildCerebellumLeaderboard(server), buildBeCerebellumed(server));
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                ServerPlayNetworking.send(p, sync);
            }
        } catch (Exception e) {
            LOGGER.error("Failed to broadcast cerebellum", e);
        }
    }

    /** 确保小脑榜计分板存在（服务器启动时创建，无需等死亡事件） */
    static void ensureCerebellumObjectives(MinecraftServer server) {
        try {
            var scoreboard = server.getScoreboard();
            if (scoreboard.getObjective("kgxnbang") == null) {
                scoreboard.addObjective("kgxnbang", net.minecraft.world.scores.criteria.ObjectiveCriteria.DUMMY,
                    net.minecraft.network.chat.Component.literal("小脑榜"),
                    net.minecraft.world.scores.criteria.ObjectiveCriteria.RenderType.INTEGER, false, null);
            }
            if (scoreboard.getObjective("kgxnbang_punish") == null) {
                scoreboard.addObjective("kgxnbang_punish", net.minecraft.world.scores.criteria.ObjectiveCriteria.DUMMY,
                    net.minecraft.network.chat.Component.literal("小脑惩罚次数"),
                    net.minecraft.world.scores.criteria.ObjectiveCriteria.RenderType.INTEGER, false, null);
            }
        } catch (Exception e) {
            LOGGER.error("Failed to ensure cerebellum objectives", e);
        }
    }

    /**
     * 构建小脑榜：以计分板为权威数据源（kgxnbang=当前次数, kgxnbang_punish=已受惩罚次数）。
     * 管理员可用 /scoreboard players set 指令实时修改，此处读取即实时反映。
     */
    static List<SyncCerebellumSettingsPacket.CerebellumEntry> buildCerebellumLeaderboard(MinecraftServer server) {
        try {
            var scoreboard = server.getScoreboard();
            var currentObj = scoreboard.getObjective("kgxnbang");
            var punishObj = scoreboard.getObjective("kgxnbang_punish");

            // 玩家名 → UUID（在线优先，其次档案缓存）
            Map<String, UUID> uuidByName = new HashMap<>();
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                uuidByName.put(player.getName().getString(), player.getUUID());
            }

            // 从计分板读取所有分数条目（holder 名即玩家名）
            Map<String, Integer> currentScores = new HashMap<>();
            Map<String, Integer> punishScores = new HashMap<>();
            for (var holder : scoreboard.getTrackedPlayers()) {
                String holderName = holder.getScoreboardName();
                if (holderName == null || holderName.isEmpty()) continue;
                try {
                    if (currentObj != null) {
                        int s = scoreboard.getOrCreatePlayerScore(holder, currentObj).get();
                        if (s != 0) currentScores.put(holderName, s);
                    }
                } catch (Exception ignored) {
                }
                try {
                    if (punishObj != null) {
                        int s = scoreboard.getOrCreatePlayerScore(holder, punishObj).get();
                        if (s != 0) punishScores.put(holderName, s);
                    }
                } catch (Exception ignored) {
                }
            }

            // 合并所有玩家名
            Set<String> allNames = new HashSet<>();
            allNames.addAll(currentScores.keySet());
            allNames.addAll(punishScores.keySet());

            List<SyncCerebellumSettingsPacket.CerebellumEntry> entries = new ArrayList<>();
            for (String name : allNames) {
                UUID uuid = uuidByName.get(name);
                if (uuid == null) {
                    try {
                        var profileOpt = server.getProfileCache().get(name);
                        if (profileOpt.isPresent()) {
                            uuid = profileOpt.get().getId();
                        }
                    } catch (Exception ignored) {
                    }
                }
                if (uuid == null) {
                    // 3.2.4：三级解析兜底（在线/索引/离线 MD5）——与全链路口径一致；
                    // 原为裸名 MD5（nameUUIDFromBytes），既非离线 UUID 规则也查不到真数据
                    uuid = OfflineUuid.of(name);
                }
                entries.add(new SyncCerebellumSettingsPacket.CerebellumEntry(
                    uuid, name,
                    currentScores.getOrDefault(name, 0),
                    punishScores.getOrDefault(name, 0),
                    CerebellumStorage.getPendingCount(uuid),
                    CerebellumStorage.getCurrentRequired(uuid, CerebellumStorage.getSettings().getRequiredDeaths())));
            }
            entries.sort((a, b) -> {
                int cmp = Integer.compare(b.punishmentCount(), a.punishmentCount());
                if (cmp != 0) return cmp;
                return Integer.compare(b.currentCount(), a.currentCount());
            });
            return entries;
        } catch (Exception e) {
            LOGGER.error("Failed to build cerebellum leaderboard", e);
            return new ArrayList<>();
        }
    }

    /**
     * 构建被小脑统计（被脑次数降序，最多 30 条）：
     * 可怜之人方块（最可怜/次可怜/也可怜，取前 3）与补偿表单（最多 30 人）共用此数据。
     */
    static List<SyncCerebellumSettingsPacket.BeCerebellumedEntry> buildBeCerebellumed(MinecraftServer server) {
        try {
            List<SyncCerebellumSettingsPacket.BeCerebellumedEntry> list = new ArrayList<>();
            for (Map.Entry<UUID, Integer> e : CerebellumStorage.getAllBeCerebellumedCounts().entrySet()) {
                UUID uuid = e.getKey();
                String name = CerebellumStorage.getBeCerebellumedName(uuid);
                if (name == null) {
                    ServerPlayer sp = server.getPlayerList().getPlayer(uuid);
                    if (sp != null) name = sp.getName().getString();
                }
                if (name == null) continue; // 无名字记录（旧数据）跳过
                list.add(new SyncCerebellumSettingsPacket.BeCerebellumedEntry(uuid, name, e.getValue()));
            }
            list.sort((a, b) -> Integer.compare(b.count(), a.count()));
            return list.size() > 30 ? new ArrayList<>(list.subList(0, 30)) : list;
        } catch (Exception e) {
            LOGGER.error("Failed to build be-cerebellumed stats", e);
            return new ArrayList<>();
        }
    }
}
