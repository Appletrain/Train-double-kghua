package com.cowboymod.actor.item;

import dev.doctor4t.wathe.util.ShopEntry.Type;
import io.wifi.starrailexpress.game.KillerKnifeDurability;
import io.wifi.starrailexpress.index.TMMItems;
import io.wifi.starrailexpress.util.ShopEntry;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;
import org.agmas.noellesroles.utils.RoleUtils;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * 演员「道具刀」商店条目（09-01 新版残月刀机制，175 金币）：
 * - 刀自带 3 点耐久（MAX_DAMAGE 数据组件标记，与基座残月刀同款），击杀消耗 1 点；
 * - 耐久耗尽不消失（无法使用，但不会碎掉）；
 * - 再次购买时：背包里有耗尽的道具刀 → 原地刷新回满 3 点（不新发刀）；
 *   没有 → 发一把全新 3 耐久道具刀。
 * - 耐久消耗由 ActorRole.onUseKnifeHit 负责（gate 于 !isDurabilityModeEnabled 防基座双倍消耗）；
 *   左键击退拦截由 ActorKnifeLeftClickMixin 负责。
 * 扣款在 wathe 父类（ShopEntry 购买流程），这里只负责物品发放钩子。
 */
public class ActorKnifeShopEntry extends ShopEntry {

    public ActorKnifeShopEntry(int price) {
        super(TMMItems.KNIFE.getDefaultInstance(), price, Type.WEAPON);
        ItemStack stack = this.stack();
        stack.set(DataComponents.CUSTOM_NAME, Component.literal("道具刀"));
        stack.set(DataComponents.LORE, new ItemLore(List.of(
                Component.translatable("item.western_cowboy.actor_knife.desc").withStyle(ChatFormatting.GRAY))));
    }

    @Override
    public boolean onBuy(@NotNull Player player) {
        // 已有耗尽的道具刀 → 原地刷新（不消失，再购买 = 恢复耐久）
        if (KillerKnifeDurability.refreshDepletedKnives(player)) {
            return true;
        }
        ItemStack fresh = this.stack().copy();
        KillerKnifeDurability.applyFreshDurability(fresh);
        return RoleUtils.insertStackInFreeSlot(player, fresh);
    }
}
