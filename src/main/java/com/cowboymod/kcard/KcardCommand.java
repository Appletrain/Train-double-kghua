package com.cowboymod.kcard;

import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/**
 * 游戏内入口 {@code /kcard}：无权限门槛、只查自己（身份 = 执行者玩家名，客户端无法指定他人）。
 *
 * <p>命令本身不打开界面——先向网站发只读查询（{@link KcardBridge#sendQuery}），
 * 网站回包 {@code kcard.holdings} 后由服务端把 S2C 发给本人，客户端收到才开
 * {@code KcardBrowseScreen}（打开时刻列表已就绪，无中间加载态）。
 * 网站未连接 → 聊天栏提示，不打开空界面。
 */
public final class KcardCommand {
    private KcardCommand() {}

    public static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
            dispatcher.register(Commands.literal("kcard").executes(KcardCommand::execute)));
    }

    private static int execute(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        ServerPlayer player = context.getSource().getPlayerOrException();
        if (KcardBridge.sendQuery(player)) {
            player.displayClientMessage(Component.literal("§7正在从列车小网站获取你的传说K卡…"), true);
        } else {
            player.displayClientMessage(Component.literal("§c列车网站未连接，暂时无法查看K卡，请稍后再试"), false);
        }
        return 1;
    }
}
