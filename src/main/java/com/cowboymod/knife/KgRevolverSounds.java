package com.cowboymod.knife;

import com.cowboymod.CowboyMod;
import com.habitrain.lottery.api.skin.SkinItems;
import com.habitrain.lottery.api.skin.SkinSounds;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/**
 * kg 左轮的 8 个音效（3.4.80）。
 *
 * <p><b>音效全在 mod jar 里</b>：{@code assets/western_cowboy/sounds/kg_revolver/*.ogg} +
 * {@code assets/western_cowboy/sounds.json} 的 8 条 {@code kg_revolver.*}。不走资源包 ——
 * 服务器做不了资源包，这是用户 2026-11-10 明确驳回上一版的第一条理由。
 *
 * <p><b>为什么这里用 {@link SoundEvent#createVariableRangeEvent} 而不是往
 * {@code BuiltInRegistries.SOUND_EVENT} 里注册</b>：这 8 个音效<b>从不经过网络包</b>
 * （只有本地 {@code playLocalSound}，和服务端原版枪声的客户端替换），播放时
 * {@code SoundManager} 直接按 {@link SoundEvent#getLocation()} 查客户端的
 * {@code sounds.json}，不需要注册表条目。往注册表里塞反而会和 SRE/wathe 的 registrar 抢 id。
 *
 * <p><b>开关存放位置</b>：<b>上游皮肤系统那一套</b>（3.4.81 起）——物品栈上的
 * {@code SkinComponents.CUSTOM_SOUND}，由皮肤柜里的「声音 开/关」按钮经
 * {@code SkinNetwork$SoundRequest} → {@code HabiSkinPlayerApi.setCustomSoundEnabled}
 * 写进 {@code PlayerLotteryStore} 并重新应用到已装备的物品栈。缺省（没有这个组件）= 开。
 *
 * <p>放栈上而不是玩家身上，是为了让<b>其他玩家的客户端</b>也能读到「开枪的人开没开声音」——
 * 这决定他们听到的是你的枪声还是原版列车枪声。
 */
public final class KgRevolverSounds {

    public static final SoundEvent SHOT = event("shot");
    public static final SoundEvent CYLINDER_OPEN = event("cylinder_open");
    public static final SoundEvent CYLINDER_CLOSE = event("cylinder_close");
    public static final SoundEvent HAMMER = event("hammer");
    public static final SoundEvent LOAD = event("load");
    public static final SoundEvent SPIN_CYLINDER = event("spin_cylinder");
    public static final SoundEvent SPIN_GUN = event("spin_gun");
    public static final SoundEvent TRIGGER = event("trigger");

    private KgRevolverSounds() {}

    private static SoundEvent event(String name) {
        return SoundEvent.createVariableRangeEvent(
                ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "kg_revolver." + name));
    }

    /**
     * 这件左轮的音效开关（缺省开）——就是皮肤柜里那个按钮的状态。
     *
     * <p>为什么不是直接用 {@link SkinSounds#isEnabled(ItemStack)}：它内部先要
     * {@code SkinItems.entryOf(stack)} 命中且 {@code SkinSounds.supports} 为真，否则一律
     * <b>返回 false</b>。而我们的判定（{@link KgRevolver#isKgRevolver}）也认「只带 SRE 皮肤名」
     * 的左轮（演员的玩具枪），那种栈上没有上游的 SKIN 条目 —— 直接调会把声音误判成「关」。
     * 所以：没有上游条目就按缺省「开」，有就走上游（它读 CUSTOM_SOUND，缺省也是开）。
     */
    public static boolean enabled(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return true;
        }
        try {
            if (SkinItems.entryOf(stack) == null) {
                return true;
            }
            return SkinSounds.isEnabled(stack);
        } catch (Throwable t) {
            // 上游抽奖 mod 版本过旧（没有 SkinSounds）时退回缺省「开」，绝不因开关崩游戏
            return true;
        }
    }

    /**
     * <b>只给本地玩家</b>播一个音效（{@link net.minecraft.world.level.Level#playLocalSound} 在
     * 客户端以外是空实现，也不会发包，所以别人听不到）。
     */
    public static void playLocal(Player player, SoundEvent sound, float volume, float pitch) {
        if (player == null || sound == null) {
            return;
        }
        player.level().playLocalSound(player.getX(), player.getEyeY(), player.getZ(),
                sound, SoundSource.PLAYERS, volume, pitch, false);
    }
}
