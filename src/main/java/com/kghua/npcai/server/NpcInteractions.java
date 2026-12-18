package com.kghua.npcai.server;

import com.kghua.npcai.data.NpcAdminStorage;
import com.kghua.npcai.data.NpcData;
import com.kghua.npcai.data.NpcDataManager;
import com.kghua.npcai.data.PlayerMapGroupStorage;
import com.kghua.npcai.data.TeleportPoint;
import com.kghua.npcai.data.TeleportPointStorage;
import com.kghua.npcai.network.AddTeleportPointPacket;
import com.kghua.npcai.network.ExecuteAiCommandPacket;
import com.kghua.npcai.network.ExecuteAiCommandResultPacket;
import com.kghua.npcai.network.NpcInteractC2S;
import com.kghua.npcai.network.OpenMapTeleportPacket;
import com.kghua.npcai.network.RemoveTeleportPointPacket;
import com.kghua.npcai.network.RequestMapTeleportPacket;
import com.kghua.npcai.network.RequestNpcDataPacket;
import com.kghua.npcai.network.SyncNpcDataPacket;
import com.kghua.npcai.network.TeleportRequestPacket;
import java.util.Set;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerPlayer;

public final class NpcInteractions {
    private NpcInteractions() {}

    public static void register() {
        // 模型 NPC 补命中（S3）：客户端动画四肢/手机伸出选中盒之外的部分命中 → 统一分发
        ServerPlayNetworking.registerGlobalReceiver(NpcInteractC2S.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                com.kghua.npcai.service.NpcPanelService.dispatch(context.player(), payload.blockPos());
            });
        });

        // 玩家请求同步 NPC 数据（打开传送界面时）——S3：数据来自共用单例，不再查实体
        ServerPlayNetworking.registerGlobalReceiver(RequestNpcDataPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> sendNpcData(context.player()));
        });

        // 玩家请求传送到某传送点
        ServerPlayNetworking.registerGlobalReceiver(TeleportRequestPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                // 对局进行中禁止传送（NPC管理员豁免）——服务端权威校验，防止绕过客户端
                if (isGameInProgressServer(player)) {
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c游戏中无法使用传送"));
                    return;
                }
                // 门闸：地图组成员或 NPC 管理员（entityId 已废弃，恒忽略）
                if (!PlayerMapGroupStorage.isMember(player.getUUID()) && !NpcAdminStorage.isAdmin(player.getUUID())) {
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "§c你不是地图组成员，无法使用传送面板（请管理员在管理界面添加）"));
                    return;
                }
                // 全局传送点：所有模型 NPC 共享互通
                for (TeleportPoint p : TeleportPointStorage.getPoints()) {
                    if (p.name().equals(payload.pointName())) {
                        player.teleportTo(p.x(), p.y(), p.z());
                        player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                            "§a已传送到：" + p.name()
                        ));
                        return;
                    }
                }
                player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c传送点不存在"));
            });
        });

        // 管理员添加传送点（全局存储，所有模型 NPC 共享互通）——isAdmin 门闸
        ServerPlayNetworking.registerGlobalReceiver(AddTeleportPointPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                if (!NpcAdminStorage.isAdmin(player.getUUID())) {
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c您不是NPC管理员"));
                    return;
                }
                // 同名传送点直接替换，避免重复
                TeleportPointStorage.addPoint(new TeleportPoint(
                    payload.name(), payload.x(), payload.y(), payload.z(), System.currentTimeMillis(),
                    payload.category() != null ? payload.category() : "其他"
                ));
                player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                    "§a已添加传送点：" + payload.name()
                ));
                sendNpcData(player);
            });
        });

        // 管理员删除传送点（全局存储）——isAdmin 门闸
        ServerPlayNetworking.registerGlobalReceiver(RemoveTeleportPointPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                if (!NpcAdminStorage.isAdmin(player.getUUID())) {
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c您不是NPC管理员"));
                    return;
                }
                TeleportPointStorage.removePoint(payload.name());
                player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                    "§a已删除传送点：" + payload.name()
                ));
                sendNpcData(player);
            });
        });

        // AI对话指令执行（玩家输入yes确认后触发；服务端按身份二次校验权限，防绕过）
        ServerPlayNetworking.registerGlobalReceiver(ExecuteAiCommandPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                String command = payload.command();
                if (player == null || command == null || command.trim().isEmpty()) {
                    return;
                }
                String cleaned = command.trim();
                while (cleaned.startsWith("/")) {
                    cleaned = cleaned.substring(1).trim();
                }
                if (cleaned.isEmpty() || !isAiCommandAllowed(player, cleaned)) {
                    ServerPlayNetworking.send(player, new ExecuteAiCommandResultPacket("§c该指令不可通过 NPC 对话执行"));
                    return;
                }
                context.server().getCommands().performPrefixedCommand(player.createCommandSourceStack(), cleaned);
            });
        });

        // 地图组成员按X键请求打开传送面板：服务端确认身份
        // S3：不再要求存在 NPC（传送点本就是全局存储、所有模型 NPC 共享）——仍限地图组权限。
        ServerPlayNetworking.registerGlobalReceiver(RequestMapTeleportPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                // 对局进行中禁止打开传送面板（NPC管理员豁免）——服务端权威校验
                if (isGameInProgressServer(player)) {
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c游戏中无法使用传送"));
                    return;
                }
                // 地图组成员检查（NPC管理员豁免：服主/管理员不受成员限制，与对局拦截逻辑一致）
                boolean isMember = PlayerMapGroupStorage.isMember(player.getUUID())
                    || NpcAdminStorage.isAdmin(player.getUUID());
                if (!isMember) {
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "§c你不是地图组成员，无法使用传送面板（请管理员在管理界面添加）"));
                    return;
                }
                // npcEntityId/npcName 已废弃：恒 0/空串（客户端不再据此接 NPC 实体面板）
                ServerPlayNetworking.send(player, new OpenMapTeleportPacket(true, 0, ""));
            });
        });
    }

    private static final Set<String> AI_MESSAGE_COMMANDS = Set.of("tell", "me", "teammsg");

    public static boolean isAiCommandAllowed(ServerPlayer player, String command) {
        if (player == null || command == null) return false;
        String normalized = command.trim();
        if (normalized.isEmpty() || normalized.length() > 512) return false;
        if (normalized.indexOf('\r') >= 0 || normalized.indexOf('\n') >= 0
                || normalized.indexOf('\0') >= 0 || normalized.indexOf(';') >= 0) {
            return false;
        }
        // Brigadier applies the permissions on the player's command source to every command.
        if (player.hasPermissions(2)) return true;
        String[] words = normalized.split("\\s+", 4);
        if (AI_MESSAGE_COMMANDS.contains(words[0])) return true;
        return words.length == 3 && words[0].equals("playnpc") && words[1].equals("ditu")
            && (words[2].equals("creative") || words[2].equals("adventure"))
            && (PlayerMapGroupStorage.isMember(player.getUUID()) || NpcAdminStorage.isAdmin(player.getUUID()))
            && !isGameInProgressServer(player);
    }

    /** 服务端判断当前是否对局进行中（NPC管理员豁免传送限制） */
    private static boolean isGameInProgressServer(ServerPlayer player) {
        return com.kghua.npcai.service.TrainStateService.isTeleportRestricted(player);
    }

    /** S3：数据来自共用单例（mainNpcData），entityId 已废弃恒 0。 */
    private static void sendNpcData(ServerPlayer player) {
        NpcData data = NpcDataManager.mainNpcData();
        ServerPlayNetworking.send(player, new SyncNpcDataPacket(
            0,
            data.getDisplayName(),
            data.getSkinName(),
            // 全局传送点：所有模型 NPC 共享互通
            TeleportPointStorage.getPoints()
        ));
    }
}
