package com.cowboymod.command;

import com.cowboymod.warden.WardenAngerService;
import com.cowboymod.warden.WardenPlayerComponent;
import com.cowboymod.warden.WardenRuntime;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/**
 * 监守者愤怒值测试命令（用户 2026-10-20）：
 * <pre>
 *   /cowboy warden anger set &lt;player&gt; &lt;value&gt;   // 直接设为指定值
 *   /cowboy warden anger add &lt;player&gt; &lt;value&gt;   // 在现有值上加
 * </pre>
 * 只对当前局内的监守者生效；设置后立即刷新档位效果（300 速度 I / 600 无敌+速度 II），
 * 音乐服务在下一个服务端 tick 按 ≥600 规则自动开/关。
 */
public final class CowboyWardenAngerCommand {

    private static final SimpleCommandExceptionType NOT_WARDEN = new SimpleCommandExceptionType(
            Component.translatable("cowboy.warden.anger.not_warden"));

    private CowboyWardenAngerCommand() {}

    public static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
            dispatcher.register(Commands.literal("cowboy")
                .then(Commands.literal("warden")
                    .then(Commands.literal("anger")
                        .requires(src -> src.hasPermission(Commands.LEVEL_GAMEMASTERS))
                        .then(Commands.literal("set")
                            .then(Commands.argument("player", EntityArgument.player())
                                .then(Commands.argument("value", IntegerArgumentType.integer(0, 100000))
                                    .executes(context -> execute(context, false)))))
                        .then(Commands.literal("add")
                            .then(Commands.argument("player", EntityArgument.player())
                                .then(Commands.argument("value", IntegerArgumentType.integer(0, 100000))
                                    .executes(context -> execute(context, true)))))))));
    }

    private static int execute(CommandContext<CommandSourceStack> context, boolean add)
            throws CommandSyntaxException {
        ServerPlayer target = EntityArgument.getPlayer(context, "player");
        if (!WardenRuntime.isWarden(target)) throw NOT_WARDEN.create();
        WardenPlayerComponent comp = WardenPlayerComponent.getOrNull(target);
        if (comp == null) throw NOT_WARDEN.create();

        int value = IntegerArgumentType.getInteger(context, "value");
        if (add) {
            comp.addAnger(value);
        } else {
            comp.setAnger(value);
        }
        WardenAngerService.applyTierEffects(target, comp);

        int now = (int) Math.floor(comp.getAnger());
        context.getSource().sendSuccess(() -> Component.translatable(
                add ? "cowboy.warden.anger.add.success" : "cowboy.warden.anger.set.success",
                target.getDisplayName(), value, now), true);
        return now;
    }
}
