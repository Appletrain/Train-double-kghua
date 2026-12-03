package com.cowboymod.knife.client;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;

import java.lang.reflect.Method;

/**
 * 与 FirstPersonModel（「更真实的第一人称模型」）的兼容层（3.4.68）。
 *
 * <p><b>为什么必须有这一层</b>：FPM 在 {@code ItemInHandRenderer.renderArmWithItem} 的 HEAD
 * 直接 {@code ci.cancel()}（{@code dev.tr7zw.firstperson.mixins.HeldItemRendererMixin}），
 * 条件是它自己的 {@code showVanillaHands()} 为假——本地 config 是
 * {@code "vanillaHandsMode": "OFF"}，所以<b>原版手部整条链路根本不会执行</b>。
 * 3.4.67 的刀就挂在这条链路上，等于从没画出来过。
 *
 * <p>现在我们从 {@code renderHandsWithItems} 的 HEAD 画（FPM 不碰这个方法），
 * 同时要把 FPM 画出来的「自己的整具身体」里<b>拿武器的那条/两条手臂和手里的平面贴图</b>藏掉，
 * 否则会看到「身体手臂拿着一张纸 + 旁边漂着一把 3D 武器」。
 *
 * <p>FPM 是可选依赖：用反射探测，没装/没开就一律返回 null/false，行为与没有 FPM 时一致。
 */
public final class YiyiFirstPersonCompat {

    private static final Method ENABLED = apiMethod("isEnabled");
    private static final Method RENDERING_PLAYER = apiMethod("isRenderingPlayer");

    private YiyiFirstPersonCompat() {}

    /**
     * 此刻 FPM 正在用身体模型把<b>本地玩家</b>画进第一人称、且主手被某个自定义手持皮肤接管
     * ——身体上的那条手臂与手中物品都应该由我们接手。返回该皮肤（藏哪条胳膊由它声明）。
     */
    public static ViewmodelSkin localBodySkin(Player player) {
        if (!(player instanceof net.minecraft.client.player.AbstractClientPlayer client)) return null;
        if (player != Minecraft.getInstance().player) return null;
        // forPlayer 而不是 forStack：玥饼手雷扔出当帧手上已经空了，但那 0.5s 仍由我们接管
        ViewmodelSkin skin = ViewmodelRegistry.forPlayer(client);
        if (skin == null) return null;
        // isRenderingPlayer() 只在 FPM 真正画身体的那一段为 true，天然限定作用域
        return active(ENABLED) && active(RENDERING_PLAYER) ? skin : null;
    }

    /** {@link #localBodySkin} 的布尔版（{@code ItemInHandLayer} 只需要「要不要藏」）。 */
    public static boolean hidesLocalBody(Player player) {
        return localBodySkin(player) != null;
    }

    /**
     * FPM 此刻是否正在用身体模型画<b>本地玩家</b>（第一人称把自己画进画面）。
     *
     * <p>给<b>不走 {@link ViewmodelSkin}</b> 的皮用（目前只有玥饼手雷：它走上游
     * {@code SkinEffects} 的官方皮肤链路，第一人称手里那份是物品模型）。这类皮在 FPM
     * 第一人称里必须让路——否则作者骨架的第三/第一人称接管会和身体手上的物品模型重叠。
     * 没装/没开 FPM 一律 false，行为与没有 FPM 时一致。
     */
    public static boolean renderingLocalBody(Player player) {
        return player != null && player == Minecraft.getInstance().player
                && active(ENABLED) && active(RENDERING_PLAYER);
    }

    private static Method apiMethod(String name) {
        try {
            return Class.forName("dev.tr7zw.firstperson.api.FirstPersonAPI").getMethod(name);
        } catch (LinkageError | ReflectiveOperationException e) {
            return null;   // 没装 FPM
        }
    }

    private static boolean active(Method method) {
        if (method == null) return false;
        try {
            return Boolean.TRUE.equals(method.invoke(null));
        } catch (LinkageError | ReflectiveOperationException e) {
            return false;
        }
    }
}
