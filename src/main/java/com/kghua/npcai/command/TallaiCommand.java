package com.kghua.npcai.command;

import com.kghua.npcai.player.PlayerPendingTracker;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

public class TallaiCommand {
    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        // S3：旧「创建 NPC」子树（/tallai <坐标> <皮肤名> <显示名>）随实体体系退役——
        // 模型 NPC 改为创造栏「列车AI客服」物品放置（管理员限定），/tallai 仅保留反馈标记两个子命令。
        dispatcher.register(Commands.literal("tallai")
            .requires(source -> source.hasPermission(2))
            .then(Commands.literal("requirefeedback")
                .then(Commands.argument("playerName", StringArgumentType.word())
                    .executes(ctx -> {
                        String name = StringArgumentType.getString(ctx, "playerName");
                        CommandSourceStack source = ctx.getSource();
                        ServerPlayer target = source.getServer().getPlayerList().getPlayerByName(name);
                        if (target == null) {
                            source.sendFailure(Component.literal("找不到玩家：" + name));
                            return 0;
                        }
                        PlayerPendingTracker.markFeedbackPending(target.getUUID());
                        source.sendSuccess(() -> Component.literal("已标记 " + name + " 需要填写反馈/问卷"), true);
                        return 1;
                    })))
            .then(Commands.literal("clearfeedback")
                .then(Commands.argument("playerName", StringArgumentType.word())
                    .executes(ctx -> {
                        String name = StringArgumentType.getString(ctx, "playerName");
                        CommandSourceStack source = ctx.getSource();
                        ServerPlayer target = source.getServer().getPlayerList().getPlayerByName(name);
                        if (target == null) {
                            source.sendFailure(Component.literal("找不到玩家：" + name));
                            return 0;
                        }
                        PlayerPendingTracker.clearFeedbackPending(target.getUUID());
                        source.sendSuccess(() -> Component.literal("已清除 " + name + " 的反馈/问卷标记"), true);
                        return 1;
                    })))
        );
    }
}
