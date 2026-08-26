package com.cowboymod.actor.item;

import com.cowboymod.CowboyMod;
import io.wifi.starrailexpress.content.item.KnifeItem;
import io.wifi.starrailexpress.content.item.RevolverItem;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;

/**
 * 演员专属武器：玩具枪 / 道具小刀。
 *
 * 为什么需要独立物品：SRE 的武器冷却按「物品」查表（GameConstants.ITEM_COOLDOWNS），
 * 演员需要 10s/20s 的独立冷却（原版左轮 15s、匕首 30s），必须注册新物品并写表。
 *
 * 行为完全继承自 SRE 物品（RevolverItem/KnifeItem 都是普通构造器，无需子类）：
 * - 玩具枪：GunShootPayload 按主手物品查冷却 + 必须命中 data/starrailexpress/tags/item/cooldown_guns 标签
 *   （该标签被 guns 标签引用，因此同时进入 guns / held_like_guns）
 * - 道具小刀：KnifeStabPayload 的冷却写死原版匕首，演员的 20s 冷却在 ActorRole.onUseKnifeHit 里补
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
}
