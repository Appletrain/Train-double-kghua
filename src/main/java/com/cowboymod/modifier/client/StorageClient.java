package com.cowboymod.modifier.client;

import com.cowboymod.modifier.CowboyModifiers;
import com.cowboymod.modifier.ModifierUtil;
import io.wifi.starrailexpress.cca.SREPlayerShopComponent;
import net.minecraft.world.entity.player.Player;

/**
 * 储能：只遮"显示出来的数字"，绝不动真实 {@code SREPlayerShopComponent.balance}。
 *
 * <p>为什么只遮显示：上游大量角色 HUD 用真实余额判断"技能能不能放"，全局改读取会让
 * 这些判断一起失效。真正需要挡的外部流出（小偷/强盗/存折存入）由服务端
 * {@link com.cowboymod.modifier.StorageHooks} 走公共事件单独处理。
 */
public final class StorageClient {

    private StorageClient() {}

    /** HUD 上显示的金币数：持有储能时恒为 0。 */
    public static int shownBalance(SREPlayerShopComponent shop) {
        if (shop == null) return 0;
        Player player = shop.getPlayer();
        if (player != null && ModifierUtil.has(player, CowboyModifiers.ENERGY_STORAGE)) {
            return 0;
        }
        return shop.balance;
    }
}
