package com.cowboymod.mixin.client;

import com.cowboymod.knife.KgRevolver;
import com.cowboymod.knife.KgRevolverSounds;
import com.cowboymod.knife.client.KgRevolverAnim;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * kg 左轮的开枪声替换（3.4.80）。
 *
 * <p>上游开枪链路是<b>服务端广播</b>：{@code Level.playSound(..., ITEM_REVOLVER_SHOOT, PLAYERS, 5.0F, pitch)}
 * → 所有附近客户端。所以「换枪声」只能在客户端做，照搬上游红皮的
 * {@code PistolSoundManagerMixin} 做法：{@link SoundManager#play} HEAD 拦一刀。
 *
 * <p>三步：
 * <ol>
 *   <li>认出「左轮开枪」音效（按路径含 {@code revolver} + {@code shoot}，不锁命名空间 ——
 *       事件 id 是 {@code wathe:item.revolver.shoot}，但别名不止一个）；</li>
 *   <li>找离音源 4 格内、主手拿着 kg 左轮的玩家（开枪的人）；</li>
 *   <li>他那把枪的开关<b>开</b> → 换成我们 jar 里的 {@code kg_revolver.shot}；
 *       <b>关</b> → 原版照播（用户口径：不开声音就是原版列车枪声）。</li>
 * </ol>
 *
 * <p>顺带把开枪动画推进到 FIRE（{@link KgRevolverAnim#triggerFire}）——
 * 监听范围外的声音本来就不会播，所以这里只是兜底；主链路是 {@code ShootMuzzleS2CPayload}。
 */
@Mixin(SoundManager.class)
public abstract class KgRevolverSoundMixin {

    private static final double RANGE = 4.0;
    private static final double RANGE_SQR = RANGE * RANGE;

    @Inject(method = "play", at = @At("HEAD"), cancellable = true)
    private void cowboy$kgRevolverShot(SoundInstance sound, CallbackInfo ci) {
        if (sound == null || sound.getSource() != SoundSource.PLAYERS) return;
        if (sound.isRelative()) return;
        if (!isRevolverShot(sound.getLocation())) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;

        AbstractClientPlayer shooter = nearestHolder(mc, sound.getX(), sound.getY(), sound.getZ());
        if (shooter == null) return;
        KgRevolverAnim.triggerFire(shooter.getId());

        ItemStack stack = shooter.getMainHandItem();
        if (!KgRevolverSounds.enabled(stack)) {
            return;   // 关：原版照播
        }
        // ★ 必须先 resolve 再读参数（3.4.80 二版「一开枪就崩」的根因）：
        //   SoundManager.play 只是转交给 SoundEngine，此刻这个实例还没解析过 sounds.json，
        //   而 AbstractSoundInstance.getVolume()/getPitch() 内部要解引用已解析的 Sound 记录
        //   （intermediary field_5444），未解析时是 null → NPE。
        //   上游 PistolSoundManagerMixin 也是先 resolve 再读 getVolume/getPitch。
        if (sound.resolve(mc.getSoundManager()) == null) {
            return;
        }
        // ★ 传播范围必须和原版列车枪声一模一样（用户 2026-11-10 明确要求）：音量、音高、
        //   衰减方式、相对坐标、声源位置<b>全部照抄原实例</b>，只换贴图/音频文件那一层
        //   location。声音能传多远完全由 (音量, 衰减方式) 决定，照抄 = 范围一致，
        //   不会更远也不会更近。
        SoundInstance replacement = new SimpleSoundInstance(
                KgRevolverSounds.SHOT.getLocation(), sound.getSource(),
                sound.getVolume(), sound.getPitch(), RandomSource.create(),
                sound.isLooping(), sound.getDelay(), sound.getAttenuation(),
                sound.getX(), sound.getY(), sound.getZ(), sound.isRelative());
        // 新实例也先解析一次（上游同款保护）：sounds.json 没读到就放原版，宁可不换也不崩
        if (replacement.resolve(mc.getSoundManager()) == null) {
            return;
        }
        // 这条自身的路径里没有 "shoot"，不会再次命中本注入
        mc.getSoundManager().play(replacement);
        ci.cancel();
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
            if (!KgRevolver.isKgRevolver(player.getMainHandItem())) continue;
            double d = player.distanceToSqr(x, y, z);
            if (d <= bestDist) {
                bestDist = d;
                best = player;
            }
        }
        return best;
    }
}
