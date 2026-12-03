package com.cowboymod.command;

import com.habitrain.lottery.api.skin.SkinDefinition;
import com.kghua.npcai.service.SkinGrantService;
import com.kghua.npcai.webbridge.WebException;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/**
 * 皮肤发放 / 装备测试命令（3.4.55，用户 10-30：「告诉我获取皮肤的指令，我肯定是要测试的」）。
 *
 * <pre>
 *   /cowboy skin give &lt;player&gt; yuebing              // 快捷：玥饼手雷（grenade:yuebing）
 *   /cowboy skin give &lt;player&gt; &lt;type&gt; &lt;skin&gt;      // 通用：任意已注册皮肤
 * </pre>
 *
 * <p>语义 =「解锁 + 立刻装备」：上游 {@code SkinableItemMixin} 每个 inventory tick 会把已装备
 * 皮肤写进物品栈的 {@code SREDataComponentTypes.SKIN} 组件，所以装备完下一 tick 手上/背包里的
 * 手雷就换皮了，不用再去翻 SRE 皮肤柜。命令幂等，重复执行只是重复装备。
 *
 * <p>权限 = 2（GAMEMASTERS），仅在线玩家；网站那条离线发放链路（{@code skin.grant}）不变。
 */
public final class CowboySkinCommand {

    private CowboySkinCommand() {}

    public static void register() {
        var skinArg = Commands.argument("skin", StringArgumentType.word())
                .executes(ctx -> give(ctx,
                        StringArgumentType.getString(ctx, "type"),
                        StringArgumentType.getString(ctx, "skin")));
        var typeArg = Commands.argument("type", StringArgumentType.word())
                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                        SkinDefinition.SUPPORTED_TYPES, builder))
                .then(skinArg);
        var playerArg = Commands.argument("player", EntityArgument.player())
                // 快捷分支：/cowboy skin give <player> yuebing
                .then(Commands.literal("yuebing").executes(ctx -> give(ctx, "grenade", "yuebing")))
                // 通用分支：/cowboy skin give <player> <type> <skin>
                .then(typeArg);
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
            dispatcher.register(Commands.literal("cowboy")
                .then(Commands.literal("skin")
                    .then(Commands.literal("give")
                        .requires(src -> src.hasPermission(Commands.LEVEL_GAMEMASTERS))
                        .then(playerArg)))));
    }

    private static int give(CommandContext<CommandSourceStack> context, String type, String skin)
            throws CommandSyntaxException {
        ServerPlayer target = EntityArgument.getPlayer(context, "player");
        SkinGrantService.GrantResult result;
        try {
            result = SkinGrantService.grantAndEquip(target, type, skin);
        } catch (WebException e) {
            throw new SimpleCommandExceptionType(Component.literal(e.getMessage())).create();
        }
        String detail = result.newlyUnlocked() || result.newlyEquipped()
                ? (result.newlyUnlocked() ? "已解锁并装备" : "已装备")
                : "本就已解锁并装备";
        context.getSource().sendSuccess(() -> Component.literal(
                "§6皮肤 " + result.type() + ":" + result.skin() + " → " + target.getGameProfile().getName()
                        + "（" + detail + "）"), true);
        target.sendSystemMessage(Component.literal(
                "§d已为你装备皮肤：§f" + result.type() + ":" + result.skin()));
        return 1;
    }
}
