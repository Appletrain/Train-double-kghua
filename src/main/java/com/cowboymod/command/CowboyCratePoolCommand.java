package com.cowboymod.command;

import com.cowboymod.crate.FollowRefCratePool;
import com.cowboymod.grenade.YuebingCratePool;
import com.cowboymod.knife.YiyiBladeCratePool;
import com.mojang.brigadier.context.CommandContext;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;

/**
 * 开箱池命令（3.4.64，3.4.78 起同时管两条规则）。
 *
 * <pre>
 *   /cowboy cratepool          // 只读：逐箱显示「视界 / 玥饼 / 一一刃」权重与单抽概率
 *   /cowboy cratepool apply    // 立刻把两条规则各补一次（幂等）
 * </pre>
 *
 * <p>两条规则都是「哪个箱子里有事件视界（grenade/black_hole），就给哪个箱子补本皮肤」，
 * 权重默认与视界一致：
 * <ul>
 *   <li>玥饼手雷 {@code grenade/yuebing}（3.4.64）；</li>
 *   <li>一一刃 {@code knife/yiyi_blade}（3.4.78，用户 2026-11-04：红皮，只能箱子抽出）。</li>
 * </ul>
 *
 * <p>权限 = 2（GAMEMASTERS）。自动补池**每份配置各自只做一次**（写回 {@code applied=true} 后
 * 开服不再扫描、也不再打日志）；这条命令强制重跑，用于改完配置后不重启验证、或换存档后重新跟随。
 */
public final class CowboyCratePoolCommand {

    private CowboyCratePoolCommand() {}

    public static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
            dispatcher.register(Commands.literal("cowboy")
                .then(Commands.literal("cratepool")
                    .requires(src -> src.hasPermission(Commands.LEVEL_GAMEMASTERS))
                    .executes(CowboyCratePoolCommand::status)
                    .then(Commands.literal("apply").executes(CowboyCratePoolCommand::apply)))
                // 3.4.80：kg 左轮音效开关（主手那把枪的开关；玩家命令，不需要权限）
                .then(Commands.literal("gunsound")
                    .executes(CowboyCratePoolCommand::toggleGunSound)
                    .then(Commands.literal("on").executes(ctx -> setGunSound(ctx, true)))
                    .then(Commands.literal("off").executes(ctx -> setGunSound(ctx, false))))
                // 3.4.88：一一刃「动作开/关」（按玩家；皮肤柜里也有同一个按钮，不占按键）
                .then(Commands.literal("bladeaction")
                    .executes(CowboyCratePoolCommand::toggleBladeAction)
                    .then(Commands.literal("on").executes(ctx -> setBladeAction(ctx, true)))
                    .then(Commands.literal("off").executes(ctx -> setBladeAction(ctx, false))))));
    }

    private static int toggleGunSound(CommandContext<CommandSourceStack> context) {
        try {
            com.cowboymod.knife.KgRevolverServerInit.toggle(context.getSource().getPlayerOrException());
            return 1;
        } catch (Exception e) {
            context.getSource().sendFailure(Component.literal("§c只有玩家能改这个开关"));
            return 0;
        }
    }

    private static int setGunSound(CommandContext<CommandSourceStack> context, boolean on) {
        try {
            com.cowboymod.knife.KgRevolverServerInit.apply(
                    context.getSource().getPlayerOrException(), on);
            return 1;
        } catch (Exception e) {
            context.getSource().sendFailure(Component.literal("§c只有玩家能改这个开关"));
            return 0;
        }
    }

    private static int toggleBladeAction(CommandContext<CommandSourceStack> context) {
        try {
            com.cowboymod.knife.YiyiBladeActionServerInit.toggle(
                    context.getSource().getPlayerOrException());
            return 1;
        } catch (Exception e) {
            context.getSource().sendFailure(Component.literal("§c只有玩家能改这个开关"));
            return 0;
        }
    }

    private static int setBladeAction(CommandContext<CommandSourceStack> context, boolean on) {
        try {
            com.cowboymod.knife.YiyiBladeActionServerInit.apply(
                    context.getSource().getPlayerOrException(), on);
            return 1;
        } catch (Exception e) {
            context.getSource().sendFailure(Component.literal("§c只有玩家能改这个开关"));
            return 0;
        }
    }

    private static int status(CommandContext<CommandSourceStack> context) {
        context.getSource().sendSuccess(
                () -> Component.literal("§6玥饼开箱池§7：§f" + YuebingCratePool.describe()), false);
        context.getSource().sendSuccess(
                () -> Component.literal("§6一一刃开箱池§7：§f" + YiyiBladeCratePool.describe()), false);
        return 1;
    }

    private static int apply(CommandContext<CommandSourceStack> context) {
        // 手动命令强制重跑：不受配置里 applied=true 的限制。
        FollowRefCratePool.Result yuebing = YuebingCratePool.ensure(true);
        context.getSource().sendSuccess(
                () -> Component.literal("§6玥饼开箱池§7：§f" + yuebing.message()), true);
        FollowRefCratePool.Result yiyi = YiyiBladeCratePool.ensure(true);
        context.getSource().sendSuccess(
                () -> Component.literal("§6一一刃开箱池§7：§f" + yiyi.message()), true);
        return yuebing.error() || yiyi.error() ? 0 : 1;
    }
}
