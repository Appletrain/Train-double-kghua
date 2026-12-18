package com.kghua.npcai.command;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.kghua.npcai.NpcAiMod;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import net.fabricmc.fabric.api.command.v2.ArgumentTypeRegistry;
import net.minecraft.commands.synchronization.SingletonArgumentInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

/**
 * NPC 名称参数类型（09-10 用户需求）：中文名可不加引号直接输入。
 *
 * Brigadier 自带 StringArgumentType.string() 的无引号分支只接受 [0-9A-Za-z_.+-]，
 * 中文会被当成参数结束 → 传送点名称必须加引号才能用。此处无引号分支改为
 * 「读到空白为止」（接受任意 Unicode 字符，相当于只读一个词），引号分支沿用
 * Brigadier 原语义（名称含空格时仍可用引号包裹）。当前使用方：/playnpc tp。
 */
public final class NpcNameArgumentType implements ArgumentType<String> {
    private static final SimpleCommandExceptionType ERROR_EMPTY =
        new SimpleCommandExceptionType(Component.literal("名称不能为空"));

    private static final NpcNameArgumentType INSTANCE = new NpcNameArgumentType();

    private NpcNameArgumentType() {
    }

    public static NpcNameArgumentType npcName() {
        return INSTANCE;
    }

    /** 从上下文取名称（与 StringArgumentType.getString 等价，命名更直观） */
    public static String getName(CommandContext<?> context, String name) {
        return context.getArgument(name, String.class);
    }

    /** Both sides must publish the same ID and argument class before command tree sync. */
    public static void register() {
        ArgumentTypeRegistry.registerArgumentType(ResourceLocation.fromNamespaceAndPath("western_cowboy", "npc_name"),
                NpcNameArgumentType.class, SingletonArgumentInfo.contextFree(NpcNameArgumentType::npcName));
        NpcAiMod.LOGGER.info("[npcai] 自定义指令参数类型 western_cowboy:npc_name 已注册");
    }

    @Override
    public String parse(StringReader reader) throws CommandSyntaxException {
        if (reader.canRead() && reader.peek() == '"') {
            return reader.readQuotedString();
        }
        int start = reader.getCursor();
        while (reader.canRead() && !Character.isWhitespace(reader.peek())) {
            reader.skip();
        }
        if (reader.getCursor() == start) {
            throw ERROR_EMPTY.createWithContext(reader);
        }
        return reader.getString().substring(start, reader.getCursor());
    }
}
