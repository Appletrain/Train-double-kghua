package com.cowboymod.warden;

import com.cowboymod.warden.item.SonicBombItem;
import com.cowboymod.warden.item.WardenArmItem;
import com.cowboymod.warden.item.WardenVeilItem;
import com.mojang.serialization.Codec;
import io.wifi.starrailexpress.index.TMMItems;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * 监守者物品。除手臂外，其余「购买型」物品只作为商店图标/购买凭证，
 * 不进入背包（耳朵/深暗之域/深暗怒火/尖啸体购买后立即生效）。
 */
public final class WardenItems {
    private WardenItems() {}

    public static final Item WARDEN_ARM = register("warden_arm",
            new WardenArmItem(new Item.Properties().stacksTo(1)));
    public static final Item WARDEN_EAR = register("warden_ear", new Item(new Item.Properties()));
    public static final Item WARDEN_DARKNESS = register("warden_darkness", new Item(new Item.Properties()));
    public static final Item WARDEN_RAGE = register("warden_rage", new Item(new Item.Properties()));
    public static final Item WARDEN_SHRIEKER = register("warden_shrieker", new Item(new Item.Properties()));
    /**
     * 幽匿声爆（3.4.45）：蓄力音波武器。右键蓄力、松开击杀前方锥形/柱形范围，
     * 释放后消耗；不再是 SRE 手雷。详见 {@link SonicBombItem}。
     */
    public static final Item WARDEN_SONIC_BOMB = register("warden_sonic_bomb",
            new SonicBombItem(new Item.Properties().stacksTo(1)));
    /** 幽匿帷幕：深暗之域/共鸣期间强制装备在头盔栏的「全黑」物品（不可见、不可摘） */
    public static final Item WARDEN_VEIL = register("warden_veil", new WardenVeilItem(new Item.Properties()));

    /**
     * 手臂「特殊形态」标记（3.4.29）。
     *
     * <p>两种形态只改模型：普通 = 套在手上（旧版），特殊 = 悬浮在玩家旁边的单手握拳。
     * 形态必须所有客户端一致（别人看你时不能还是套在手上），所以由服务端每 tick 按
     * {@link WardenArmForm#shouldUseSpecial(Player)} 把该组件写到物品栈上；组件随物品栈/
     * 装备栏同步，客户端渲染只读这个组件。
     *
     * <p>物品图标不读该组件，始终用原先的手臂模型（{@code warden_arm.json}，
     * 3.4.33 起恢复为 3.4.28 的无 overrides 版本）；该组件只决定世界内渲染走哪条路径。
     *
     * <p>约定只存 {@code true}：普通形态直接 {@code remove} 组件，NBT 保持干净。
     */
    public static final DataComponentType<Boolean> ARM_SPECIAL = Registry.register(
            BuiltInRegistries.DATA_COMPONENT_TYPE,
            ResourceKey.create(Registries.DATA_COMPONENT_TYPE,
                    ResourceLocation.fromNamespaceAndPath(WardenConstants.MOD_ID, "arm_special")),
            DataComponentType.<Boolean>builder()
                    .persistent(Codec.BOOL)
                    .networkSynchronized(ByteBufCodecs.BOOL)
                    .build());

    /**
     * 监守者专属开锁器标记（3.4.27）。
     *
     * <p>为什么不做成真正的新物品：SRE 的门锁判定是
     * {@code stack.is(TMMItems.LOCKPICK)}（按物品身份比对），商店/角色初始物品/开锁逻辑
     * 也散落着同样的检查；换成新物品 ID 就会开不了门。
     *
     * <p>所以改为给「监守者手里的那个开锁器堆」打一个数据组件：
     * 组件随物品栈同步，效果等同专属物品——别人的开锁器不带组件。
     *
     * <p><b>3.4.29 修正</b>：光有组件还不够——组件同步到所有客户端，别人看到监守者的
     * 开锁器也会变 sculk。模型谓词再叠加本地观察者判定
     * {@code WardenClient.isWardenView()}，只有监守者本人看得到 sculk，
     * 其他杀手/平民一律回退 wathe 原版模型（{@code CowboyModClient#registerLockpickSkin}）。
     */
    public static final DataComponentType<Boolean> WARDEN_LOCKPICK = Registry.register(
            BuiltInRegistries.DATA_COMPONENT_TYPE,
            ResourceKey.create(Registries.DATA_COMPONENT_TYPE,
                    ResourceLocation.fromNamespaceAndPath(WardenConstants.MOD_ID, "warden_lockpick")),
            DataComponentType.<Boolean>builder()
                    .persistent(Codec.BOOL)
                    .networkSynchronized(ByteBufCodecs.BOOL)
                    .build());

    private static Item register(String name, Item item) {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath(WardenConstants.MOD_ID, name);
        return Registry.register(BuiltInRegistries.ITEM, ResourceKey.create(Registries.ITEM, id), item);
    }

    /** 给一个物品栈打上「监守者开锁器」标记；不是开锁器则忽略。 */
    public static void markLockpick(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return;
        if (!stack.is(TMMItems.LOCKPICK)) return;
        if (stack.has(WARDEN_LOCKPICK)) return;
        stack.set(WARDEN_LOCKPICK, Boolean.TRUE);
    }

    public static boolean isWardenLockpick(ItemStack stack) {
        return stack != null && !stack.isEmpty() && stack.has(WARDEN_LOCKPICK);
    }

    /** 手臂是否被标记为特殊形态（= 悬浮拳；见 {@link #ARM_SPECIAL}）。 */
    public static boolean isArmSpecial(ItemStack stack) {
        return stack != null && !stack.isEmpty() && Boolean.TRUE.equals(stack.get(ARM_SPECIAL));
    }

    /**
     * 把玩家背包里（主背包+快捷栏+盔甲+副手）所有开锁器打成监守者专属。
     * 每 5t 由 {@code WardenServerTick} 对监守者调用一次：不管是商店买的、
     * SRE 开局发的还是地上捡的，都会在 0.25s 内变成 sculk 皮肤。
     */
    public static void markLockpicks(Player player) {
        Inventory inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            markLockpick(inventory.getItem(i));
        }
    }

    public static void register() {
        // 静态字段在类加载时完成注册；此方法只用于保证类被初始化
    }
}
