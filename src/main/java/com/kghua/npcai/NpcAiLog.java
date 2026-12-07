package com.kghua.npcai;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 独立日志持有类，避免纯 JVM 数据/协议/结算服务因引用 {@link NpcAiMod#LOGGER}
 * 而提前触发 {@code NpcAiMod} 静态方块/物品初始化。
 */
public final class NpcAiLog {
    public static final Logger LOGGER = LoggerFactory.getLogger("western_cowboy.npcai");

    private NpcAiLog() {}
}
