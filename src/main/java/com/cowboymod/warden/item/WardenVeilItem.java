package com.cowboymod.warden.item;

import net.minecraft.world.item.Item;

/**
 * 幽匿帷幕「深暗之幕」：3.4.46 起只是**历史遗留物品**，不再装备、不再渲染、
 * 也不再承担全黑效果。
 *
 * <p>用户 2026-10-23 口径：全黑装备不要占任何装备栏（旧实现放头盔栏会把头盔顶掉，
 * 决斗的背包快照还会把它永久带出来）。全黑改由服务端
 * {@link com.cowboymod.warden.network.WardenVeilPayload} 直接驱动客户端叠层，
 * 这个物品保留注册只为兼容旧存档里可能残留的堆叠
 * （{@link com.cowboymod.warden.WardenDarknessService#sweepLegacyVeil} 会清掉）。
 */
public class WardenVeilItem extends Item {
    public WardenVeilItem(Properties properties) {
        super(properties);
    }
}
