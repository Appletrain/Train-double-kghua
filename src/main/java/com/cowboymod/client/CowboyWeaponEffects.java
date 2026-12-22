package com.cowboymod.client;

import com.cowboymod.knife.KgRevolver;
import com.cowboymod.knife.KgRevolverSounds;
import com.cowboymod.knife.NewYearRevolver;
import com.cowboymod.knife.NewYearRevolverSounds;
import com.cowboymod.knife.client.KgRevolverAnim;
import com.cowboymod.knife.client.NewYearRevolverAnim;
import io.wifi.starrailexpress.contract.client.ClientWeaponEffectEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;

final class CowboyWeaponEffects {
    private CowboyWeaponEffects() {}
    private static final double RANGE_SQR = 16.0;

    static void register() {
        ClientWeaponEffectEvents.SHOT.register(shooter -> triggerFire(shooter.getMainHandItem(), shooter.getId()));
        ClientWeaponEffectEvents.FLASH.register(shooter -> isCustomRevolver(shooter.getMainHandItem()));
        ClientWeaponEffectEvents.SOUND.register(CowboyWeaponEffects::replaceShot);
    }

    private static SoundInstance replaceShot(SoundInstance sound) {
        if (sound == null || sound.getSource() != SoundSource.PLAYERS) return sound;
        if (sound.isRelative()) return sound;
        if (!isRevolverShot(sound.getLocation())) return sound;

        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return sound;

        AbstractClientPlayer shooter = nearestHolder(mc, sound.getX(), sound.getY(), sound.getZ());
        if (shooter == null) return sound;

        ItemStack stack = shooter.getMainHandItem();
        triggerFire(stack, shooter.getId());
        if (!KgRevolverSounds.enabled(stack)) {
            return sound;   // 关：原版照播
        }
        // ★ 必须先 resolve 再读参数（3.4.80 二版「一开枪就崩」的根因）：
        //   SoundManager.play 只是转交给 SoundEngine，此刻这个实例还没解析过 sounds.json，
        //   而 AbstractSoundInstance.getVolume()/getPitch() 内部要解引用已解析的 Sound 记录
        //   （intermediary field_5444），未解析时是 null → NPE。
        //   上游 手枪声音替换 也是先 resolve 再读 getVolume/getPitch。
        if (sound.resolve(mc.getSoundManager()) == null) {
            return sound;
        }
        // ★ 传播范围必须和原版列车枪声一模一样（用户 2026-11-10 明确要求）：音量、音高、
        //   衰减方式、相对坐标、声源位置<b>全部照抄原实例</b>，只换贴图/音频文件那一层
        //   location。声音能传多远完全由 (音量, 衰减方式) 决定，照抄 = 范围一致，
        //   不会更远也不会更近。
        ResourceLocation shotLocation = NewYearRevolver.isNewYear(stack)
                ? NewYearRevolverSounds.SHOT.getLocation()
                : KgRevolverSounds.SHOT.getLocation();
        SoundInstance replacement = new SimpleSoundInstance(
                shotLocation, sound.getSource(),
                sound.getVolume(), sound.getPitch(), RandomSource.create(),
                sound.isLooping(), sound.getDelay(), sound.getAttenuation(),
                sound.getX(), sound.getY(), sound.getZ(), sound.isRelative());
        // 新实例也先解析一次（上游同款保护）：sounds.json 没读到就放原版，宁可不换也不崩
        if (replacement.resolve(mc.getSoundManager()) == null) {
            return sound;
        }
        return replacement;
    }

    /** 路径里同时有 {@code revolver} 和 {@code shoot}（大小写不敏感）。 */
    private static boolean isRevolverShot(ResourceLocation location) {
        if (location == null) return false;
        String path = location.getPath().toLowerCase(java.util.Locale.ROOT);
        return path.contains("revolver") && path.contains("shoot");
    }

    private static AbstractClientPlayer nearestHolder(Minecraft mc, double x, double y, double z) {
        AbstractClientPlayer best = null;
        double bestDist = RANGE_SQR;
        for (AbstractClientPlayer player : mc.level.players()) {
            if (!isCustomRevolver(player.getMainHandItem())) continue;
            double d = player.distanceToSqr(x, y, z);
            if (d <= bestDist) {
                bestDist = d;
                best = player;
            }
        }
        return best;
    }

    private static boolean isCustomRevolver(ItemStack stack) {
        return KgRevolver.isKgRevolver(stack) || NewYearRevolver.isNewYear(stack);
    }

    private static void triggerFire(ItemStack stack, int entityId) {
        if (KgRevolver.isKgRevolver(stack)) {
            KgRevolverAnim.triggerFire(entityId);
        } else if (NewYearRevolver.isNewYear(stack)) {
            NewYearRevolverAnim.triggerFire(entityId);
        }
    }
}
