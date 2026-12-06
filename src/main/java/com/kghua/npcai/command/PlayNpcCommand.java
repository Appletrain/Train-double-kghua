package com.kghua.npcai.command;

import com.kghua.npcai.data.Contribution;
import com.kghua.npcai.data.ContributionStorage;
import com.kghua.npcai.data.PlayerMapGroupStorage;
import com.kghua.npcai.data.TeleportPoint;
import com.kghua.npcai.data.TeleportPointStorage;
import com.kghua.npcai.service.TrainStateService;
import com.kghua.npcai.webbridge.WebBridge;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.Vec3Argument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;

import java.util.UUID;

/**
 * /playnpc exportcontribution &lt;投稿ID&gt; — 导出投稿为 Markdown（权限 2）
 * /playnpc tp &lt;名称&gt; &lt;坐标&gt; &lt;分类&gt; — 添加全局传送点（权限 2，所有模型 NPC 共享互通）
 * /playnpc ditu &lt;creative/adventure&gt; — 仅地图组成员可用，切换创造/冒险模式
 * /playnpc Guessing &lt;金额&gt; &lt;目标&gt; — 发起列车网站「快捷竞猜」（权限 2）
 *
 * <p>S3：旧「创建/删除/列表 NPC」与 /tpnpc 子树已随实体体系退役（模型 NPC 改为创造栏物品放置）。
 */
public class PlayNpcCommand {
    private static final SuggestionProvider<CommandSourceStack> MODE_SUGGESTIONS = (ctx, builder) -> {
        builder.suggest("creative");
        builder.suggest("adventure");
        return builder.buildFuture();
    };

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("playnpc")
            .then(Commands.literal("exportcontribution")
                .requires(source -> source.hasPermission(2))
                .then(Commands.argument("contributionId", StringArgumentType.string())
                    .executes(ctx -> {
                        CommandSourceStack source = ctx.getSource();
                        try {
                            UUID uuid = UUID.fromString(StringArgumentType.getString(ctx, "contributionId"));
                            Contribution c = ContributionStorage.get(uuid);
                            if (c == null) {
                                source.sendFailure(Component.literal("§c投稿不存在"));
                                return 0;
                            }
                            String[] result = ContributionStorage.exportToMarkdownText(c);
                            if (result != null) {
                                // 导出内容发回执行者客户端，由客户端保存到本地游戏文件夹
                                if (source.getEntity() instanceof net.minecraft.server.level.ServerPlayer player) {
                                    net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(player,
                                        new com.kghua.npcai.network.ExportResultPacket("juesetougao", result[0], result[1]));
                                    source.sendSuccess(() -> Component.literal("§a投稿已导出：" + result[0]), true);
                                } else {
                                    source.sendFailure(Component.literal("§c导出只能在游戏内执行"));
                                }
                            } else {
                                source.sendFailure(Component.literal("§c投稿导出失败"));
                            }
                            return 1;
                        } catch (IllegalArgumentException e) {
                            source.sendFailure(Component.literal("§c投稿ID格式错误"));
                            return 0;
                        }
                    })))
            .then(Commands.literal("tp")
                .requires(source -> source.hasPermission(2))
                .then(Commands.argument("name", NpcNameArgumentType.npcName())
                    .then(Commands.argument("pos", Vec3Argument.vec3())
                        .then(Commands.argument("category", StringArgumentType.greedyString())
                            .suggests((ctx, builder) -> {
                                for (String c : TeleportPoint.CATEGORIES) {
                                    builder.suggest("\"" + c + "\""); // 中文类型用引号包裹
                                }
                                return builder.buildFuture();
                            })
                            .executes(ctx -> {
                                String name = NpcNameArgumentType.getName(ctx, "name");
                                Vec3 pos = Vec3Argument.getVec3(ctx, "pos");
                                String category = StringArgumentType.getString(ctx, "category");
                                CommandSourceStack source = ctx.getSource();

                                if (!(source.getEntity() instanceof ServerPlayer player)) {
                                    source.sendFailure(Component.literal("该命令只能由玩家执行"));
                                    return 0;
                                }

                                // 校验分类合法，非法归入"其他"
                                String cat = "其他";
                                for (String c : TeleportPoint.CATEGORIES) {
                                    if (c.equals(category)) {
                                        cat = c;
                                        break;
                                    }
                                }
                                final String finalCat = cat;

                                // 全局传送点存储：所有 NPC 共享互通（同名替换）
                                TeleportPointStorage.addPoint(new TeleportPoint(
                                    name, pos.x, pos.y, pos.z, System.currentTimeMillis(), finalCat
                                ));

                                source.sendSuccess(
                                    () -> Component.literal("§a已添加传送点：" + name + "（" + formatCoord(pos.x) + ", " + formatCoord(pos.y) + ", " + formatCoord(pos.z) + "，分类：" + finalCat + "）"),
                                    true
                                );
                                return 1;
                            })))))
            .then(Commands.literal("ditu")
                .then(Commands.argument("mode", StringArgumentType.word())
                    .suggests(MODE_SUGGESTIONS)
                    .executes(ctx -> {
                        if (!(ctx.getSource().getEntity() instanceof ServerPlayer player)) {
                            ctx.getSource().sendFailure(Component.literal("该命令只能由玩家执行"));
                            return 0;
                        }
                        if (!PlayerMapGroupStorage.isMember(player.getUUID())) {
                            ctx.getSource().sendFailure(Component.literal("只有地图组成员可以使用该指令"));
                            return 0;
                        }
                        if (TrainStateService.isTeleportRestricted(player)) {
                            ctx.getSource().sendFailure(Component.literal("§c对局或休息区期间禁止切换游戏模式"));
                            return 0;
                        }
                        String mode = StringArgumentType.getString(ctx, "mode");
                        if ("creative".equalsIgnoreCase(mode)) {
                            player.setGameMode(GameType.CREATIVE);
                            ctx.getSource().sendSuccess(() -> Component.literal("已切换为创造模式"), false);
                            return 1;
                        } else if ("adventure".equalsIgnoreCase(mode)) {
                            player.setGameMode(GameType.ADVENTURE);
                            ctx.getSource().sendSuccess(() -> Component.literal("已切换为冒险模式"), false);
                            return 1;
                        } else {
                            ctx.getSource().sendFailure(Component.literal("模式只能是 creative 或 adventure"));
                            return 0;
                        }
                    })))
            // /playnpc Guessing <金额10~50> <玩家|@a|@p>（09-09 需求 5）：
            // 向目标玩家发起列车网站「快捷竞猜」（网站竞猜开放后可用）。目标玩家面前弹 10s 半透明面板
            // （花费 N K币/剩余K币/esc退出/三选项），面板数据由网站 predict.open 响应经 predict.panel 下发；
            // 玩家点选项 → C2S → 上行 predict.bet → 网站扣款，结算随对局 winner 派彩（无新增结算）。
            .then(Commands.literal("Guessing")
                .requires(source -> source.hasPermission(2))
                .then(Commands.argument("amount", IntegerArgumentType.integer(10, 50))
                    .then(Commands.argument("targets", StringArgumentType.greedyString())
                        .suggests((ctx, builder) -> {
                            builder.suggest("@a");
                            for (net.minecraft.server.level.ServerPlayer p : ctx.getSource().getServer().getPlayerList().getPlayers()) {
                                builder.suggest(p.getName().getString());
                            }
                            return builder.buildFuture();
                        })
                        .executes(ctx -> guessingOpen(ctx))))));

    }

    private static String formatCoord(double v) {
        if (v == (long) v) return String.valueOf((long) v);
        return String.format("%.2f", v);
    }

    /**
     * /playnpc Guessing 执行（09-09 需求 5）：解析目标（@a/@p/玩家名，多空格分隔），
     * 收集在线目标名单上行 WebBridge event predict.open {targets, amount}。
     * 面板本身由网站回发的 predict.panel 打开（PredictHandler → S2C），此处只负责发起请求。
     */
    private static int guessingOpen(CommandContext<CommandSourceStack> ctx) {
        int amount = IntegerArgumentType.getInteger(ctx, "amount");
        String targetsArg = StringArgumentType.getString(ctx, "targets");
        CommandSourceStack source = ctx.getSource();

        if (!(source.getEntity() instanceof ServerPlayer executor)) {
            source.sendFailure(Component.literal("该命令只能由玩家执行"));
            return 0;
        }

        java.util.List<ServerPlayer> targets = resolveTargets(source, targetsArg, executor);
        if (targets.isEmpty()) {
            source.sendFailure(Component.literal("§c没有找到任何在线目标玩家（" + targetsArg + "）"));
            return 0;
        }
        // 按在线名单去重后的名字上报（网站以玩家名=账号为准取余额）
        java.util.List<String> names = new java.util.ArrayList<>();
        for (ServerPlayer t : targets) {
            String n = t.getName().getString();
            if (!names.contains(n)) names.add(n);
        }

        JsonObject ev = new JsonObject();
        ev.addProperty("type", "event");
        JsonObject body = new JsonObject();
        body.addProperty("type", "predict.open");
        JsonObject data = new JsonObject();
        JsonArray arr = new JsonArray();
        for (String n : names) arr.add(n);
        data.add("targets", arr);
        data.addProperty("amount", amount);
        body.add("data", data);
        ev.add("event", body);

        if (!WebBridge.sendReliable(ev)) {
            source.sendFailure(Component.literal("§c列车网站未连接，无法发起快捷竞猜"));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("§a已向 " + names.size() + " 位玩家发起「快捷竞猜」（花费 " + amount
            + " K币/人）：" + String.join("、", names)), true);
        return 1;
    }

    /** 目标解析：@a = 全部在线玩家；@p/@s = 执行者；否则按空格分隔的玩家名逐个查找 */
    private static java.util.List<ServerPlayer> resolveTargets(CommandSourceStack source, String arg, ServerPlayer executor) {
        java.util.List<ServerPlayer> out = new java.util.ArrayList<>();
        String s = arg.trim();
        if ("@a".equals(s)) {
            out.addAll(source.getServer().getPlayerList().getPlayers());
        } else if ("@p".equals(s) || "@s".equals(s)) {
            out.add(executor);
        } else {
            for (String name : s.split("\\s+")) {
                if (name.isEmpty()) continue;
                ServerPlayer p = source.getServer().getPlayerList().getPlayerByName(name);
                if (p != null && !out.contains(p)) out.add(p);
            }
        }
        return out;
    }
}
