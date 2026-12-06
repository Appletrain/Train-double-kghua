package com.cowboymod;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 独立日志持有类，避免纯 JVM 数据/恢复/规则逻辑因引用 {@link CowboyMod#LOGGER}
 * 而提前触发 {@code CowboyMod} 静态实体类型初始化。
 */
public final class CowboyLog {
    public static final Logger LOGGER = LoggerFactory.getLogger("western_cowboy");

    private CowboyLog() {}
}
