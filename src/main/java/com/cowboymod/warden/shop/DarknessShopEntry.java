package com.cowboymod.warden.shop;

import com.cowboymod.warden.WardenConstants;
import com.cowboymod.warden.WardenDarknessService;
import dev.doctor4t.wathe.util.ShopEntry.Type;
import io.wifi.starrailexpress.cca.SREWorldBlackoutComponent;
import io.wifi.starrailexpress.game.GameConstants;
import io.wifi.starrailexpress.index.TMMItems;
import io.wifi.starrailexpress.util.ShopEntry;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;

/**
 * 深暗之域：150 金币（12-12 用户口径：80 → 150）。3.4.37 起<b>完全当作杀手熄灯</b>处理（用户 2026-10-21 口径）：
 *
 * <ul>
 *   <li>购买冷却只有一个来源——{@link TMMItems#BLACKOUT} 的共享冷却。任一杀手熄灯后，
 *       监守者的深暗之域立刻进入完全相同的冷却（剩余秒数以熄灯系统写入的为准）；</li>
 *   <li>监守者开启深暗之域时，镜像 SRE {@code useBlackout} 的写入：先给全场所有玩家
 *       写 {@link GameConstants#getBlackoutCooldownGlobal()}，所以其他杀手的熄灯也会一起
 *       进 CD；再给自己写自身冷却；</li>
 *   <li>自身冷却固定为 {@link WardenConstants#DEEP_DARK_COOLDOWN_TICKS}（300s，用户
 *       2026-10-21 口径：正常 CD 与正常杀手熄灯一样是 300s），不再随服务器
 *       {@code blackoutCooldown} 配置变化（旧 {@code darknessReadyAt} 已删除）。</li>
 * </ul>
 *
 * 对「杀手阵营以外」的存活玩家 20s 内 4s 全黑 / 1s 正常交替。
 * 开启期间全场播放原版监守者靠近心跳（见 {@link WardenDarknessService#startDeepDark}）。
 */
public class DarknessShopEntry extends ShopEntry {
    public DarknessShopEntry() {
        super(WardenShop.named(Items.SCULK_CATALYST, "shop.western_cowboy.warden.darkness",
                "shop.western_cowboy.warden.darkness.desc"), 150, Type.TOOL);
    }

    @Override
    public boolean canBuy(Player player) {
        // 3.4.37：深暗之域 = 熄灯，只看共享的 BLACKOUT 冷却（其他杀手熄灯也会进 CD）。
        if (player.getCooldowns().isOnCooldown(TMMItems.BLACKOUT)) {
            setFailedMessage(Component.translatable("message.western_cowboy.warden.shared_blackout_cooldown"));
            return false;
        }
        // 3.4.43：普通熄灯生效期间不允许再叠加（triggerBlackout(boolean,int) 自己不挡重复触发，
        // 重叠会给同一批灯重复追加 detail，恢复时机错乱）。
        SREWorldBlackoutComponent blackout = SREWorldBlackoutComponent.getInstance(player.level());
        if (blackout != null && blackout.isBlackoutActive()) {
            setFailedMessage(Component.translatable("message.western_cowboy.warden.shared_blackout_cooldown"));
            return false;
        }
        return true;
    }

    @Override
    public boolean onBuy(Player player) {
        if (!(player instanceof ServerPlayer serverPlayer)) return false;
        // 开场即全场播放原版「监守者在附近」心跳，之后每 2s 一下（全场音效）。
        WardenDarknessService.startDeepDark(serverPlayer);
        // 镜像 SREPlayerShopComponent.useBlackout 的共享冷却写入（不调用 useBlackout，避免二次触发世界熄灯）：
        // 先全场写共享冷却；再给自己写自身冷却（后写覆盖先写）。
        // 自身冷却固定 300s（用户 2026-10-21 口径：与正常杀手熄灯一样），不读取服务器 blackoutCooldown。
        player.level().players().forEach(p ->
                p.getCooldowns().addCooldown(TMMItems.BLACKOUT, GameConstants.getBlackoutCooldownGlobal()));
        player.getCooldowns().addCooldown(TMMItems.BLACKOUT, WardenConstants.DEEP_DARK_COOLDOWN_TICKS);
        // 商店格子的统一冷却罩按格子物品读取，必须把冷却也写到深暗之域的图标物品上。
        player.getCooldowns().addCooldown(Items.SCULK_CATALYST, WardenConstants.DEEP_DARK_COOLDOWN_TICKS);
        return true;
    }
}
