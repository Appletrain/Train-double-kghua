package com.kghua.npcai.command;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.kghua.npcai.NpcAiMod;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import net.minecraft.commands.synchronization.ArgumentTypeInfo;
import net.minecraft.commands.synchronization.ArgumentTypeInfos;
import net.minecraft.commands.synchronization.SingletonArgumentInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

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

    /**
     * 注册到参数类型序列化表（10-03 修复）：自定义 ArgumentType 不注册的话，
     * 服务器向玩家同步指令树时 byClass 查表失败，抛 Unrecognized argument type，
     * 玩家进服即被踢（日志表现为 Couldn't place player in world / 无效的玩家数据）。
     *
     * 1.21.1 没有公开注册 API：vanilla 的注册走 private static register(
     * Registry, String, Class, ArgumentTypeInfo)，它同时写 BY_CLASS（序列化查表）
     * 和 BuiltInRegistries.COMMAND_ARGUMENT_TYPE（网络 id 注册表，客户端反序列化用）。
     * 这里按「参数签名」反射找到该方法（不用方法名——生产环境经 intermediary
     * 重映射后方法名会变，签名恒定），行为与 vanilla bootstrap 完全一致。
     * 由 NpcAiMod.onInitialize() 调用（双端均执行，网络序列化两端都要）。
     */
    public static void register() {
        try {
            ArgumentTypeInfo<?, ?> info = SingletonArgumentInfo.contextFree(NpcNameArgumentType::npcName);
            Method target = null;
            for (Method m : ArgumentTypeInfos.class.getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (Modifier.isStatic(m.getModifiers()) && p.length == 4
                        && p[0] == Registry.class
                        && p[1] == String.class
                        && p[2] == Class.class
                        && p[3] == ArgumentTypeInfo.class) {
                    target = m;
                    break;
                }
            }
            if (target == null) {
                throw new IllegalStateException(
                    "未找到 ArgumentTypeInfos.register(Registry,String,Class,ArgumentTypeInfo)");
            }
            target.setAccessible(true);
            target.invoke(null, BuiltInRegistries.COMMAND_ARGUMENT_TYPE,
                "western_cowboy:npc_name", NpcNameArgumentType.class, info);
            NpcAiMod.LOGGER.info("[npcai] 自定义指令参数类型 western_cowboy:npc_name 已注册");
        } catch (ReflectiveOperationException e) {
            // 初始化即失败优于「进服才踢人」：注册不成功立刻炸出清晰原因
            throw new RuntimeException("NpcNameArgumentType 注册失败（否则玩家进服会被踢）", e);
        }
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
