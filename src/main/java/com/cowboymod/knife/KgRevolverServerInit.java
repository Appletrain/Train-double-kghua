package com.cowboymod.knife;

import com.cowboymod.CowboyMod;
import com.cowboymod.knife.net.KgRevolverSoundTogglePayload;
import com.habitrain.lottery.api.player.HabiAssetResult;
import com.habitrain.lottery.api.player.HabiSkinPlayerApi;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

/**
 * kg 左轮的服务端接线（3.4.80，3.4.81 改走上游皮肤系统）。
 *
 * <p>开关的<b>唯一真源</b>是上游抽奖 mod 的皮肤声音设置
 * （{@code HabiSkinPlayerApi.setCustomSoundEnabled} → {@code PlayerLotteryStore} →
 * 重新写进已装备物品栈的 {@code SkinComponents.CUSTOM_SOUND}）。这样：
 * <ul>
 *   <li>皮肤柜里的「声音 开/关」按钮和 {@code /cowboy gunsound} <b>是同一个开关</b>，不会各说各话；</li>
 *   <li>状态随物品栈同步给所有客户端，别人能据此决定播哪一版枪声；</li>
 *   <li>重进 / 换枪后由上游 {@code applyAllEquipped} 自动补写。</li>
 * </ul>
 */
public final class KgRevolverServerInit {

    private KgRevolverServerInit() {}

    public static void register() {
        PayloadTypeRegistry.playC2S().register(
                KgRevolverSoundTogglePayload.TYPE, KgRevolverSoundTogglePayload.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(KgRevolverSoundTogglePayload.TYPE,
                (payload, context) -> context.server().execute(
                        () -> apply(context.player(), payload.enabled())));
    }

    /** 改左轮音效开关（写上游皮肤系统，与皮肤柜按钮同一份数据）；返回改完之后的值。 */
    public static boolean apply(ServerPlayer player, boolean enabled) {
        ItemStack stack = player.getMainHandItem();
        String type = null;
        String skinId = null;
        String label = "左轮";
        if (KgRevolver.isKgRevolver(stack)) {
            type = KgRevolver.TYPE;
            skinId = KgRevolver.SKIN_ID;
            label = "kg 左轮";
        } else {
            NewYearRevolver.Variant variant = NewYearRevolver.variantOf(stack);
            if (variant != null) {
                type = NewYearRevolver.TYPE;
                skinId = variant.skinId;
                label = "元旦限定左轮";
            }
        }
        if (type == null) {
            feedback(player, "§7[左轮] §f请先把它拿在主手");
            return false;
        }
        try {
            HabiAssetResult result = HabiSkinPlayerApi.setCustomSoundEnabled(
                    player, type, skinId, enabled);
            if (!result.ok()) {
                feedback(player, "§c" + label + "音效保存失败§7：" + result.message());
                return KgRevolverSounds.enabled(stack);
            }
        } catch (Throwable t) {
            // 上游抽奖 mod 版本过旧（没有声音开关 API）：不改数据，如实回一句
            feedback(player, "§c当前服务器的皮肤系统不支持音效开关");
            return KgRevolverSounds.enabled(stack);
        }
        player.getInventory().setChanged();
        boolean value = KgRevolverSounds.enabled(stack);
        feedback(player, "§6" + label + "音效§7：§f" + (value ? "开" : "关") + "§7（与皮肤柜同步）");
        return value;
    }

    /** 切一下（给 {@code /cowboy gunsound toggle} 用）。 */
    public static boolean toggle(ServerPlayer player) {
        ItemStack stack = player.getMainHandItem();
        if (!KgRevolver.isKgRevolver(stack) && !NewYearRevolver.isNewYear(stack)) {
            feedback(player, "§7[左轮] §f请先把它拿在主手");
            return false;
        }
        return apply(player, !KgRevolverSounds.enabled(stack));
    }

    private static void feedback(ServerPlayer player, String text) {
        player.displayClientMessage(Component.literal(text), true);
        CowboyMod.LOGGER.debug("[kg_revolver] {}", text);
    }
}
