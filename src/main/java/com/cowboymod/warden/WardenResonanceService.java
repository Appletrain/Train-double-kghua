package com.cowboymod.warden;

import com.cowboymod.WesternCowboyComponent;
import com.cowboymod.warden.network.WardenAnimNet;
import com.cowboymod.warden.network.WardenAnimPayload;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.phys.Vec3;
import org.agmas.noellesroles.init.ModEffects;

/**
 * 尖啸共鸣演出（方案 §11.3；2026-10-20 按尖啸体储存愤怒分成两档）：
 *
 * <ul>
 *   <li><b>&lt;300</b>：私人演出。只有监守者本人被硬控并锁第三人称固定机位；
 *       动画本身对附近玩家同样播放（各自普通视角、可自由转头），他们不吃黑暗/缓慢/硬控，
 *       音效是落点处的一个范围音；</li>
 *   <li><b>≥300</b>：全场演出。所有同维度玩家看到同一段出场动画并被硬控
 *       （移动/背包/使用/技能全禁 + 缓慢 V），非队友额外获得黑暗脉动可隐约看见。</li>
 * </ul>
 *
 * 两档都播放整段动画（161/24 s ≈ 6.708s + 片头 1s 冻结，硬控 155t），镜头从落点正前 3 格、
 * 高 1.0 格平视，缓慢推到正前 5 格、高 1.5 格平视；模型朝向锁定施法瞬间的 bodyYaw。
 * 落点在施法瞬间确定并立即传送（视觉上由动画覆盖）；<b>动画开始瞬间尖啸体立即消失</b>，
 * 结束时按施法瞬间储存的愤怒全额结算（无上限）。
 */
public final class WardenResonanceService {
    private WardenResonanceService() {}

    public static boolean start(ServerPlayer warden) {
        WardenPlayerComponent comp = WardenPlayerComponent.get(warden);
        if (!comp.hasShrieker()) {
            warden.displayClientMessage(Component.translatable("message.western_cowboy.warden.no_shrieker"), true);
            return false;
        }

        ServerLevel level = warden.serverLevel();
        Vec3 target = WardenShriekerService.teleportTarget(level, comp);
        if (target == null) {
            WardenShriekerService.discard(warden, comp);
            warden.displayClientMessage(Component.translatable("message.western_cowboy.warden.no_shrieker"), true);
            return false;
        }

        // 分支只看「施法瞬间」尖啸体里储存的愤怒（结束结算前读取）。
        boolean big = comp.getShriekerAnger() >= WardenConstants.RESONANCE_BIG_ANGER;
        // 3.4.43：记录传送前的位置，演出结束在原地补放一个新尖啸体。
        comp.setResonanceOriginPos(warden.blockPosition());

        warden.teleportTo(level, target.x, target.y, target.z, warden.getYRot(), warden.getXRot());
        warden.setNoGravity(true);
        warden.setInvulnerable(true);

        int ticks = WardenConstants.RESONANCE_TICKS;
        warden.addEffect(new MobEffectInstance(ModEffects.INVINCIBLE, ticks, 0, false, false, true));
        warden.addEffect(new MobEffectInstance(ModEffects.MOVE_BANED, ticks, 0, false, false, true));
        warden.addEffect(new MobEffectInstance(ModEffects.INVENTORY_BANED, ticks, 0, false, false, true));
        warden.addEffect(new MobEffectInstance(ModEffects.USED_BANED, ticks, 0, false, false, true));
        warden.addEffect(new MobEffectInstance(ModEffects.SKILL_BANED, ticks, 0, false, false, true));
        // 缓慢 V 包含监守者本人（他本来就不可操作，无副作用）
        warden.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, ticks, 4, false, false, true));

        comp.startResonance(level.getGameTime() + ticks);
        // 用户口径（2026-10-20）：动画开始的一瞬间尖啸体就消失。只摘实体、留愤怒，
        // finish() 仍按施法瞬间的储存愤怒结算。
        WardenShriekerService.detach(warden, comp);

        if (big) {
            // ≥300：全场硬控整段动画 + 所有人看监守者娘出场 + 非队友黑暗脉动
            hardControlAudience(level, warden, ticks);
            WardenAnimNet.broadcastResonanceStart(warden, target, warden.yBodyRot);
            WardenDarknessService.startResonance(warden);
            level.playSound(null, BlockPos.containing(target), SoundEvents.WARDEN_EMERGE,
                    SoundSource.PLAYERS, 1.5F, 1.0F);
        } else {
            // <300：本人硬控 + 固定机位观看；附近玩家同样能看到这段动画（各自原视角，无硬控），
            // 音效是落点处的范围音（不是只发给本人的通知音）。
            WardenAnimNet.broadcastResonanceStartPrivate(warden, target, warden.yBodyRot);
            level.playSound(null, BlockPos.containing(target), SoundEvents.WARDEN_EMERGE,
                    SoundSource.PLAYERS, 1.5F, 1.0F);
        }
        return true;
    }

    /** 全场版硬控：同维度所有存活非旁观玩家（监守者本人已单独锁定）。 */
    private static void hardControlAudience(ServerLevel level, ServerPlayer warden, int ticks) {
        for (ServerPlayer target : level.players()) {
            if (target == warden || target.isSpectator() || !target.isAlive()) continue;
            if (WesternCowboyComponent.isDuelActive(target.getUUID())) continue;
            target.addEffect(new MobEffectInstance(ModEffects.MOVE_BANED, ticks, 0, false, false, true));
            target.addEffect(new MobEffectInstance(ModEffects.INVENTORY_BANED, ticks, 0, false, false, true));
            target.addEffect(new MobEffectInstance(ModEffects.USED_BANED, ticks, 0, false, false, true));
            target.addEffect(new MobEffectInstance(ModEffects.SKILL_BANED, ticks, 0, false, false, true));
            // 缓慢 V 由 WardenDarknessService.startResonance 统一给（含队友）
        }
    }

    /** 演出结束（WardenServerTick 在到期时调用）。 */
    public static void finish(ServerPlayer warden) {
        WardenPlayerComponent comp = WardenPlayerComponent.get(warden);
        if (!comp.isResonating()) return;

        warden.setNoGravity(false);
        warden.setInvulnerable(false);
        comp.takeShriekerAnger();
        comp.stopResonance();
        // 提前收尾时客户端立即收回出场模型/第三视角（正常 155t 到时由客户端自行结束）
        WardenAnimNet.broadcast(warden, WardenAnimPayload.KIND_RESONANCE_STOP);
        // 3.4.43 用户口径：传送后在传送前的位置留下一个新尖啸体，初始愤怒 0
        //（旧储存愤怒已全部转给本体）。注意顺序：必须在 takeShriekerAnger 之后。
        BlockPos origin = comp.getResonanceOriginPos();
        comp.setResonanceOriginPos(null);
        if (origin != null) {
            WardenShriekerService.placeAt(warden, comp, origin, 0.0D);
        }
        WardenDarknessService.endResonance(warden.getServer());
    }
}
