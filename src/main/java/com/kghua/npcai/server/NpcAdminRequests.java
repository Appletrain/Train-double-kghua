package com.kghua.npcai.server;

import com.kghua.npcai.data.CerebellumStorage;
import com.kghua.npcai.data.CompensationSettingsStore;
import com.kghua.npcai.data.CompensationStorage;
import com.kghua.npcai.data.NpcAdminStorage;
import com.kghua.npcai.data.NpcData;
import com.kghua.npcai.data.NpcDataManager;
import com.kghua.npcai.data.PlayerMapGroupStorage;
import com.kghua.npcai.data.RoleRepository;
import com.kghua.npcai.data.TeleportPointStorage;
import com.kghua.npcai.network.ManagePlayerPacket;
import com.kghua.npcai.network.OpenNpcAdminPacket;
import com.kghua.npcai.network.RequestPlayerListPacket;
import com.kghua.npcai.network.RequestTitlePacket;
import com.kghua.npcai.network.SaveTitlePacket;
import com.kghua.npcai.network.SyncCerebellumSettingsPacket;
import com.kghua.npcai.network.SyncCompensationRulesPacket;
import com.kghua.npcai.network.SyncCompensationSettingsPacket;
import com.kghua.npcai.network.SyncPlayerListPacket;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import static com.kghua.npcai.server.CerebellumService.buildBeCerebellumed;
import static com.kghua.npcai.server.CerebellumService.buildCerebellumLeaderboard;

public final class NpcAdminRequests {
    private NpcAdminRequests() {}

    public static void register() {
        // 管理员请求在线玩家列表
        ServerPlayNetworking.registerGlobalReceiver(RequestPlayerListPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer admin = context.player();
                if (!isNpcAdminOrOp(admin)) return;
                syncPlayerList(admin);
            });
        });

        // 管理员管理玩家
        ServerPlayNetworking.registerGlobalReceiver(ManagePlayerPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer admin = context.player();
                if (!isNpcAdminOrOp(admin)) {
                    admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c无权限管理玩家"));
                    return;
                }
                ServerPlayer target = context.server().getPlayerList().getPlayer(payload.playerId());
                if (target == null) {
                    admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c目标玩家不在线"));
                    return;
                }
                switch (payload.action()) {
                    case "op" -> {
                        if (!admin.hasPermissions(3)) {
                            admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c仅 3 级及以上管理员可执行 OP 变更"));
                            return;
                        }
                        if (target.hasPermissions(2)) {
                            context.server().getPlayerList().deop(target.getGameProfile());
                            admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§a已取消 " + target.getName().getString() + " 的管理员权限"));
                        } else {
                            context.server().getPlayerList().op(target.getGameProfile());
                            admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§a已设置 " + target.getName().getString() + " 为管理员"));
                        }
                    }
                    case "mapgroup" -> {
                        if (PlayerMapGroupStorage.isMember(target.getUUID())) {
                            PlayerMapGroupStorage.remove(target.getUUID());
                            admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§a已将 " + target.getName().getString() + " 移出地图组"));
                        } else {
                            PlayerMapGroupStorage.add(target.getUUID());
                            admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§a已将 " + target.getName().getString() + " 添加为地图组成员"));
                        }
                    }
                    case "npcadmin" -> {
                        if (NpcAdminStorage.isAdmin(target.getUUID())) {
                            NpcAdminStorage.removeAdmin(target.getUUID());
                            admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§a已取消 " + target.getName().getString() + " 的NPC管理权限"));
                        } else {
                            NpcAdminStorage.addAdmin(target.getUUID());
                            admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§a已给予 " + target.getName().getString() + " NPC管理权限"));
                        }
                    }
                    case "role" -> {
                        String roleName = payload.value().trim();
                        String roleId = RoleRepository.getEnglishId(roleName);
                        io.wifi.starrailexpress.api.SRERole matchedRole = null;
                        for (var r : io.wifi.starrailexpress.api.TMMRoles.ROLES.values()) {
                            if (r.identifier().toString().equals(roleId)
                                    || (!roleId.contains(":") && r.identifier().getPath().equals(roleId))) {
                                matchedRole = r;
                                break;
                            }
                        }
                        if (matchedRole == null) {
                            admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c未找到身份：" + roleName + "(" + roleId + ")"));
                            return;
                        }
                        var taskComp = io.wifi.starrailexpress.cca.SREPlayerTaskComponent.KEY.get(target);
                        taskComp.clear();
                        taskComp.sync();
                        org.agmas.noellesroles.utils.RoleUtils.changeRole(target, matchedRole, true, false, false);
                        admin.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                            "§a已给予身份 " + roleName + "(" + matchedRole.identifier() + ")"));
                    }
                    default -> admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c未知操作"));
                }
                syncPlayerList(admin);
            });
        });

        // 测试角色（3.4.29）：管理员添加一条测试角色
        ServerPlayNetworking.registerGlobalReceiver(com.kghua.npcai.network.SaveTestRolePacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                if (!isNpcAdminOrOp(player)) {
                    player.sendSystemMessage(Component.literal("§c您不是NPC管理员"));
                    return;
                }
                String error = com.kghua.npcai.service.TestRoleService.saveFromAdmin(player, payload);
                if (error != null) {
                    player.sendSystemMessage(Component.literal("§c" + error));
                    return;
                }
                player.sendSystemMessage(Component.literal("§a测试角色已添加"));
                com.kghua.npcai.service.TestRoleService.sync(context.server());
            });
        });

        // 测试角色（3.4.29）：管理员删除一条测试角色
        ServerPlayNetworking.registerGlobalReceiver(com.kghua.npcai.network.RemoveTestRolePacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                if (!isNpcAdminOrOp(player)) {
                    player.sendSystemMessage(Component.literal("§c您不是NPC管理员"));
                    return;
                }
                String error = com.kghua.npcai.service.TestRoleService.removeFromAdmin(player, payload.id());
                if (error != null) {
                    player.sendSystemMessage(Component.literal("§c" + error));
                    return;
                }
                player.sendSystemMessage(Component.literal("§a测试角色已删除"));
                com.kghua.npcai.service.TestRoleService.sync(context.server());
            });
        });

        // 管理员打开某玩家的称号页：回发该玩家当前称号状态（预填编辑框 + 展示区）
        ServerPlayNetworking.registerGlobalReceiver(RequestTitlePacket.TYPE, (payload, context) -> {
            context.server().execute(() -> TitleManager.handleRequest(context.player(), payload));
        });

        // 管理员点击称号页确认：校验 → 落盘 → 在线立即生效 → 提示
        ServerPlayNetworking.registerGlobalReceiver(SaveTitlePacket.TYPE, (payload, context) -> {
            context.server().execute(() -> TitleManager.handleSave(context.player(), payload));
        });
    }

    public static boolean isNpcAdminOrOp(ServerPlayer player) {
        return player != null && (NpcAdminStorage.isAdmin(player.getUUID()) || player.hasPermissions(2));
    }

    private static void syncPlayerList(ServerPlayer admin) {
        List<SyncPlayerListPacket.PlayerInfo> list = new ArrayList<>();
        Scoreboard scoreboard = admin.getServer().getScoreboard();
        for (ServerPlayer p : admin.getServer().getPlayerList().getPlayers()) {
            PlayerTeam team = scoreboard.getPlayersTeam(p.getScoreboardName());
            String teamName = "";
            String teamColor = "";
            String playerColor = "";
            if (team != null) {
                teamName = team.getDisplayName().getString();
                TextColor tc = team.getDisplayName().getStyle().getColor();
                if (tc != null) {
                    teamColor = String.format("#%06X", tc.getValue() & 0xFFFFFF);
                }
                if (team.getColor() != ChatFormatting.RESET && team.getColor().getColor() != null) {
                    playerColor = formatTeamColor(team.getColor());
                }
            }
            boolean mapGroup = PlayerMapGroupStorage.isMember(p.getUUID());
            boolean npcAdmin = NpcAdminStorage.isAdmin(p.getUUID());
            list.add(new SyncPlayerListPacket.PlayerInfo(p.getUUID(), p.getName().getString(), p.hasPermissions(2), teamName, teamColor, playerColor, mapGroup, npcAdmin));
        }
        ServerPlayNetworking.send(admin, new SyncPlayerListPacket(list));
    }

    private static String formatTeamColor(ChatFormatting color) {
        Integer rgb = color.getColor();
        if (rgb == null || rgb == -1) return "";
        return String.format("#%06X", rgb & 0xFFFFFF);
    }

    /**
     * 打开 NPC 管理端（S3：模型 NPC 体系）。
     * 数据来自共用单例 {@link NpcDataManager#mainNpcData()}（所有模型 NPC 共用一份数据），
     * entityId 已废弃恒 0；坐标显示为被右键的模型方块位置。
     */
    public static void openAdminScreen(ServerPlayer player, net.minecraft.core.BlockPos pos) {
        NpcData data = NpcDataManager.mainNpcData();
        ServerPlayNetworking.send(player, new OpenNpcAdminPacket(
            0,
            data.getDisplayName(),
            data.getSkinName(),
            pos.getX(), pos.getY(), pos.getZ(),
            data.getFollowMode().ordinal(),
            data.getViewMode().ordinal(),
            data.getScale(),
            data.getHeldItem(),
            // 全局传送点：所有模型 NPC 共享互通
            TeleportPointStorage.getPoints(),
            data.getRoamX(), data.getRoamY(), data.getRoamZ(), data.getRoamRadius()
        ));
        ServerPlayNetworking.send(player, new SyncCompensationRulesPacket(CompensationStorage.getAll()));
        ServerPlayNetworking.send(player, new SyncCompensationSettingsPacket(CompensationSettingsStore.getSettings()));
        // 测试角色列表（「测试设置」页签）
        ServerPlayNetworking.send(player, com.kghua.npcai.service.TestRoleService.buildSyncPacket());
        ServerPlayNetworking.send(player, new SyncCerebellumSettingsPacket(
            CerebellumStorage.getSettings(), buildCerebellumLeaderboard(player.getServer()), buildBeCerebellumed(player.getServer())));
    }
}
