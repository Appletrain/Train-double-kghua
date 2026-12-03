package com.cowboymod.mixin.client;

import com.cowboymod.warden.client.WardenAnimClient;
import com.cowboymod.warden.client.WardenClient;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 监守者视野 + 共鸣出场：让目标玩家的原版身体「不可见」。
 *
 * <p>两条独立来源：
 * <ul>
 *   <li>{@link WardenClient#isHiddenPlayer}：本地监守者看不到未显形/非队友玩家（方案 §8.2）；</li>
 *   <li>{@link WardenAnimClient#isEmerging}：共鸣出场整段（155t）内所有客户端（含本人）隐藏
 *       原版身体，由 {@code WardenAnimRenderer} 绘制烘焙的监守者娘 {@code extra2}；3.4.21 起
 *       出场玩家由 {@code WardenPlayerRenderMixin} 在 HEAD 直接取消整个 renderer，
 *       这里只是第二道保险。</li>
 * </ul>
 *
 * <p>只改 {@code isInvisible()} 的返回值，不改实体 metadata（服务端无感，其他玩家客户端互不影响）：
 * {@code LivingEntityRenderer.isBodyVisible() = !isInvisible()} → 原版身体不画。
 * 注意：<b>图层（盔甲/披风/手持物）不受 isBodyVisible 控制</b>——它们只看
 * {@code !isSpectator()}，由 {@code WardenPlayerRenderMixin} 的 Redirect 一并拦掉。
 *
 * <p>3.4.19：同时把 {@code isInvisibleTo(Player)} 钉成 true。原版该方法带同队
 * {@code seeFriendlyInvisibles} 例外（同队玩家/自己看自己 → false），
 * {@code LivingEntityRenderer} 会因此走 0.15 透明度「幽灵身体」分支——
 * 这就是共鸣过场里模型中间那个半透明玩家（本地玩家自己的原版身体）。</p>
 */
@Mixin(Entity.class)
public abstract class WardenInvisibleMixin {
    @Inject(method = "isInvisible", at = @At("RETURN"), cancellable = true)
    private void warden$hideFromWarden(CallbackInfoReturnable<Boolean> cir) {
        Entity self = (Entity) (Object) this;
        if (self instanceof AbstractClientPlayer player
                && (WardenClient.isHiddenPlayer(player) || WardenAnimClient.isEmerging(player))) {
            cir.setReturnValue(true);
        }
    }

    /**
     * 同队 {@code seeFriendlyInvisibles} 会让原版 {@code isInvisibleTo} 对队友（以及
     * 自己看自己）返回 false，从而把已经「不可见」的身体又画成 0.15 透明幽灵。
     * 出场/隐藏的玩家一律视为对所有人不可见，彻底去掉这层残影。
     */
    @Inject(method = "isInvisibleTo", at = @At("HEAD"), cancellable = true)
    private void warden$ghostless(Player viewer, CallbackInfoReturnable<Boolean> cir) {
        Entity self = (Entity) (Object) this;
        if (self instanceof AbstractClientPlayer player
                && (WardenClient.isHiddenPlayer(player) || WardenAnimClient.isEmerging(player))) {
            cir.setReturnValue(true);
        }
    }
}
