package com.cowboymod.actor.item;

import com.cowboymod.CowboyMod;
import io.wifi.starrailexpress.content.item.KnifeItem;
import io.wifi.starrailexpress.content.item.RevolverItem;
import io.wifi.starrailexpress.game.KillerKnifeDurability;
import io.wifi.starrailexpress.index.TMMItems;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * 演员专属武器：玩具枪 / 道具小刀。
 *
 * 为什么需要独立物品：SRE 的武器冷却按「物品」查表（GameConstants.ITEM_COOLDOWNS），
 * 演员需要独立的冷却，必须注册新物品并写表。
 *
 * 行为完全继承自 SRE 物品（RevolverItem/KnifeItem 都是普通构造器，无需子类）：
 * - 玩具枪（ACTOR_REVOLVER）：冷却 15s（CowboyMod ITEM_COOLDOWNS）。**在 GUNS 标签内**：
 *   我方 resources/data/starrailexpress/tags/item/cooldown_guns.json（replace:false）把
 *   actor_revolver 加进 cooldown_guns，而基座 GUNS = #starrailexpress:cooldown_guns + 其他枪
 *   → 玩具枪走 GunShootPayload 击杀分支（能击中/击杀别人）。
 *   「击中别人 50% 掉落」由 ActorRevolverDropMixin 实现（HEAD 判定 + RETURN 掉落，
 *   不吞掉这次击中——旧版 HEAD 清主手会让基座把玩具枪判成"非枪"跳过击杀）。
 * - 道具小刀（ACTOR_KNIFE）：注册但商店不卖（商店卖 TMMItems.KNIFE 改名「道具刀」，
 *   见 ActorKnifeShopEntry——3 点耐久的残月刀机制，KnifeStabPayload 冷却写死原版匕首）。
 */
public final class ActorItems {
    private ActorItems() {}

    public static final Item ACTOR_REVOLVER = new RevolverItem(new Item.Properties());
    public static final Item ACTOR_KNIFE = new KnifeItem(new Item.Properties());

    public static void register() {
        Registry.register(BuiltInRegistries.ITEM,
                ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "actor_revolver"), ACTOR_REVOLVER);
        Registry.register(BuiltInRegistries.ITEM,
                ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "actor_knife"), ACTOR_KNIFE);
    }

    /** 道具刀判定：演员商店卖的刀 = TMMItems.KNIFE + 道具刀名 + 3 点耐久标记（MAX_DAMAGE）。 */
    public static boolean isActorKnife(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !stack.is(TMMItems.KNIFE)) return false;
        if (!KillerKnifeDurability.isMarkedKnife(stack)) return false;
        Component name = stack.get(DataComponents.CUSTOM_NAME);
        return name != null && "道具刀".equals(name.getString());
    }
}
