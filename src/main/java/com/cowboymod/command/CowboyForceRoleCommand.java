package com.cowboymod.command;

import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.DynamicCommandExceptionType;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import io.wifi.starrailexpress.SREConfig;
import io.wifi.starrailexpress.api.SRERole;
import io.wifi.starrailexpress.api.TMMRoles;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import org.agmas.harpymodloader.Harpymodloader;

import java.util.concurrent.CompletableFuture;

/**
 * 本 mod 自带的 forceRole 替代命令：修复 SRE 解析器对 `namespace:path` 的多重身份 bug。
 *
 * 原版 /forceRole 的 RoleArgumentType 匹配逻辑是
 * `role.identifier().equals(roleId) || role.identifier().getPath().startsWith(input)`，
 * 其中 input 在 ':' 处截断——因此 `western_cowboy:actor` 会同时命中
 * 演员(exact 匹配) 与 牛仔(path "western_cowboy" 是 "western_cowboy" 的前缀) 两个角色，
 * 永远报「存在多重身份」，SRE 依赖 jar 内无法修复。
 *
 * 本命令改用修正解析：先完整 ID 精确匹配，再纯 path 唯一匹配，任何形式都能正确给身份。
 * 语义与原版一致：写入 Harpymodloader.FORCED_MODDED_ROLE_FLIP，下局开局强制分配该角色。
 */
public final class CowboyForceRoleCommand {

    private static final DynamicCommandExceptionType ROLE_NOT_FOUND = new DynamicCommandExceptionType(
        input -> Component.translatable("cowboy.forcerole.notfound", input));
    private static final DynamicCommandExceptionType ROLE_AMBIGUOUS = new DynamicCommandExceptionType(
        input -> Component.translatable("cowboy.forcerole.multiple", input));

    private CowboyForceRoleCommand() {}

    public static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            dispatcher.register(Commands.literal("cowboy")
                .then(Commands.literal("forcerole")
                    .requires(src -> src.hasPermission(SREConfig.instance().forceRoleRequiredPermission))
                    .then(Commands.argument("player", EntityArgument.player())
                        .then(Commands.argument("role", com.mojang.brigadier.arguments.StringArgumentType.greedyString())
                            .suggests(CowboyForceRoleCommand::suggestRoles)
                            .executes(CowboyForceRoleCommand::execute)))));
        });
    }

    /** 解析角色：完整 ID 精确匹配（namespace:path 或纯 path）→ 纯 path 唯一匹配（修正 SRE 的前缀 bug） */
    private static SRERole resolveRole(String input) throws CommandSyntaxException {
        for (SRERole role : TMMRoles.ROLES.values()) {
            if (role.identifier() == null) continue;
            if (role.identifier().toString().equalsIgnoreCase(input)) return role;
        }
        SRERole found = null;
        for (SRERole role : TMMRoles.ROLES.values()) {
            if (role.identifier() == null) continue;
            if (role.identifier().getPath().equalsIgnoreCase(input)) {
                if (found != null) throw ROLE_AMBIGUOUS.create(input);
                found = role;
            }
        }
        if (found == null) throw ROLE_NOT_FOUND.create(input);
        return found;
    }

    private static int execute(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        ServerPlayer target = EntityArgument.getPlayer(context, "player");
        SRERole role = resolveRole(com.mojang.brigadier.arguments.StringArgumentType.getString(context, "role").trim());
        Harpymodloader.addToForcedRoles(role, target);
        Component roleText = Harpymodloader.getRoleName(role)
            .withColor(role.color())
            .withStyle(style -> style.withClickEvent(
                new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, role.identifier().toString())));
        context.getSource().sendSuccess(() ->
            Component.translatable("cowboy.forcerole.success", roleText, target.getDisplayName()), true);
        return 1;
    }

    private static CompletableFuture<Suggestions> suggestRoles(CommandContext<CommandSourceStack> context,
                                                               SuggestionsBuilder builder) {
        String remaining = builder.getRemainingLowerCase();
        for (SRERole role : TMMRoles.ROLES.values()) {
            if (role.identifier() == null) continue;
            if (remaining.isEmpty() || role.identifier().toString().contains(remaining)) {
                builder.suggest(role.identifier().toString());
            }
        }
        return builder.buildFuture();
    }
}
