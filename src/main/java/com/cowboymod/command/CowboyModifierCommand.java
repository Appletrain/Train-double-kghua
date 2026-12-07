package com.cowboymod.command;

import com.cowboymod.modifier.CowboyModifiers;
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
import org.agmas.harpymodloader.component.WorldModifierComponent;
import org.agmas.harpymodloader.modifiers.SREModifier;

/**
 * 十个新修饰符的调试指令（不改随机分配逻辑，只方便逐条实机测试）：
 * <pre>
 *   /cowboy modifier add &lt;player&gt; &lt;id&gt;
 *   /cowboy modifier remove &lt;player&gt; &lt;id&gt;
 *   /cowboy modifier list &lt;player&gt;
 * </pre>
 * id 可写裸名（{@code scapegoat}）或全名（{@code western_cowboy:scapegoat}）。
 * 直接改 {@link WorldModifierComponent}（带 sync）；不触发 {@code ModifierAssigned}，
 * 所有效果都是"用时实时查"，所以立刻生效。
 */
public final class CowboyModifierCommand {

    private static final SimpleCommandExceptionType UNKNOWN_MODIFIER = new SimpleCommandExceptionType(
            Component.literal("未知的修饰符 id"));

    private CowboyModifierCommand() {}

    public static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
            dispatcher.register(Commands.literal("cowboy")
                .then(Commands.literal("modifier")
                    .requires(src -> src.hasPermission(Commands.LEVEL_GAMEMASTERS))
                    .then(Commands.literal("add")
                        .then(Commands.argument("player", EntityArgument.player())
                            .then(Commands.argument("id", com.mojang.brigadier.arguments.StringArgumentType.greedyString())
                                .suggests((context, builder) ->
                                        SharedSuggestionProvider.suggest(CowboyModifiers.ids(), builder))
                                .executes(context -> execute(context, true)))))
                    .then(Commands.literal("remove")
                        .then(Commands.argument("player", EntityArgument.player())
                            .then(Commands.argument("id", com.mojang.brigadier.arguments.StringArgumentType.greedyString())
                                .suggests((context, builder) ->
                                        SharedSuggestionProvider.suggest(CowboyModifiers.ids(), builder))
                                .executes(context -> execute(context, false)))))
                    .then(Commands.literal("list")
                        .then(Commands.argument("player", EntityArgument.player())
                            .executes(CowboyModifierCommand::list))))));
    }

    private static int execute(CommandContext<CommandSourceStack> context, boolean add)
            throws CommandSyntaxException {
        ServerPlayer target = EntityArgument.getPlayer(context, "player");
        String id = com.mojang.brigadier.arguments.StringArgumentType.getString(context, "id").trim();
        SREModifier modifier = CowboyModifiers.byId(id);
        if (modifier == null) throw UNKNOWN_MODIFIER.create();

        WorldModifierComponent component = WorldModifierComponent.getInstance(target.level());
        if (component == null) {
            throw new SimpleCommandExceptionType(Component.literal("世界修饰符组件不可用")).create();
        }
        if (add) {
            component.addModifier(target.getUUID(), modifier);
        } else {
            component.removeModifier(target.getUUID(), modifier);
        }

        context.getSource().sendSuccess(() -> Component.literal(
                (add ? "已给予 " : "已移除 ") + target.getGameProfile().getName() + " → "
                        + modifier.identifier()), true);
        return 1;
    }

    private static int list(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        ServerPlayer target = EntityArgument.getPlayer(context, "player");
        StringBuilder sb = new StringBuilder(target.getGameProfile().getName()).append(" 的修饰符：");
        var modifiers = WorldModifierComponent.getInstance(target.level()).getModifiers(target);
        if (modifiers == null || modifiers.isEmpty()) {
            sb.append("（无）");
        } else {
            boolean first = true;
            for (SREModifier modifier : modifiers) {
                sb.append(first ? " " : ", ").append(modifier.identifier());
                first = false;
            }
        }
        context.getSource().sendSuccess(() -> Component.literal(sb.toString()), false);
        return 1;
    }
}
