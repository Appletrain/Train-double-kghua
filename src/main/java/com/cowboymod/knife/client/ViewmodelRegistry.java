package com.cowboymod.knife.client;

import net.minecraft.world.item.ItemStack;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 第一人称自定义手持皮肤注册表（3.4.72）。
 *
 * <p>客户端 {@code onInitializeClient} 里按顺序注册；三处 mixin
 * （{@code renderHandsWithItems} / {@code renderArmWithItem} / FPM 身体）
 * 都只问这一个入口，不再各自写死皮肤 id。
 *
 * <p>顺序即优先级：同一件物品只可能命中一个皮肤（物品类型不同，不会重叠），
 * 所以这里不需要更复杂的仲裁。
 */
public final class ViewmodelRegistry {

    private static final List<ViewmodelSkin> SKINS = new CopyOnWriteArrayList<>();

    private ViewmodelRegistry() {}

    public static void register(ViewmodelSkin skin) {
        if (skin != null) {
            SKINS.add(skin);
        }
    }

    /** 这件物品被哪个皮肤接管；没人认领返回 {@code null}（原版路径）。 */
    public static ViewmodelSkin forStack(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        for (ViewmodelSkin skin : SKINS) {
            if (skin.owns(stack)) {
                return skin;
            }
        }
        return null;
    }

    /** 是否任一自定义手持皮肤接管了这件物品。 */
    public static boolean owns(ItemStack stack) {
        return forStack(stack) != null;
    }

    /**
     * 这个玩家此刻第一人称由哪个皮肤接管（允许「手上已空但动画还在播」，
     * 见 {@link ViewmodelSkin#ownsLocal}）；没人认领返回 {@code null}。
     */
    public static ViewmodelSkin forPlayer(net.minecraft.client.player.AbstractClientPlayer player) {
        if (player == null) {
            return null;
        }
        for (ViewmodelSkin skin : SKINS) {
            if (skin.ownsLocal(player)) {
                return skin;
            }
        }
        return null;
    }

    /** 当前该画的那一段（没人认领返回 {@code null}）。 */
    public static Clip clipFor(net.minecraft.client.player.AbstractClientPlayer player,
                               float partialTick) {
        if (player == null) {
            return null;
        }
        ViewmodelSkin skin = forStack(player.getMainHandItem());
        return skin == null ? null : skin.clip(player, partialTick);
    }
}
