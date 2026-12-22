package com.cowboymod.knife;

import com.cowboymod.CowboyMod;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;

/**
 * 元旦限定左轮的 3 个音效（3.5.3）。
 *
 * <p>音效全在 mod jar 里：{@code assets/western_cowboy/sounds/newyear_revolver/*.ogg} +
 * {@code assets/western_cowboy/sounds.json} 的 {@code newyear_revolver.*}。
 * 三套皮肤共用同一组声音；开关沿用上游皮肤系统（{@link com.habitrain.lottery.api.skin.SkinSounds}），
 * 与 K左轮G 的 {@link KgRevolverSounds#enabled} 同一口径。
 */
public final class NewYearRevolverSounds {

    /** 开枪声：替换原版左轮枪声，已按原实例音量/音高/衰减范围播放。 */
    public static final SoundEvent SHOT = event("shot");
    /** 拿出动作 0.0s 的音效。 */
    public static final SoundEvent DRAW = event("draw");
    /** 开枪 1.25s / 待机 0.5s 的动作音效。 */
    public static final SoundEvent ACTION = event("action");

    private NewYearRevolverSounds() {}

    private static SoundEvent event(String name) {
        return SoundEvent.createVariableRangeEvent(
                ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "newyear_revolver." + name));
    }
}
