package com.cowboymod.kcard;

import com.cowboymod.CowboyMod;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

/**
 * K卡数据组件。必须双侧注册（主初始化器在服务端与客户端都会跑）——
 * 漏注册的经典症状是客户端拿不到变体，物品落地成「无名白卡」。
 */
public final class KcardComponents {
    private KcardComponents() {}

    public static final DataComponentType<KcardVariant> KCARD_VARIANT = Registry.register(
        BuiltInRegistries.DATA_COMPONENT_TYPE,
        ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "kcard_variant"),
        DataComponentType.<KcardVariant>builder()
            .persistent(KcardVariant.CODEC)
            .networkSynchronized(KcardVariant.STREAM_CODEC)
            .build());

    public static void register() {
        // 类加载即注册（静态字段），方法体仅用于显式调用点
    }

    /** 无变体组件时返回 null（裸 /give 的卡，走兜底显示）。 */
    public static KcardVariant variantOf(ItemStack stack) {
        return stack.get(KCARD_VARIANT);
    }
}
