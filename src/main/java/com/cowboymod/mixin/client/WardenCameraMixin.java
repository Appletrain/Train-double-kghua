package com.cowboymod.mixin.client;

import com.cowboymod.warden.client.WardenAnimClient;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 共鸣出场镜头（3.4.17，两档相同）。
 *
 * <p>在 {@code Camera.setup} 末尾覆盖位置/朝向：起点 = 落点正前方 3 格、脚底 +1.0 格，
 * 在本段 155t 内 smoothstep 缓慢推到正前方 5 格、+1.5 格，全程平视（pitch=0）；
 * 水平朝向 = 出场时锁定的 bodyYaw + 180°。片头 1s 模型冻结时镜头照常移动。
 * <ul>
 *   <li>全场版（尖啸体储存愤怒 ≥300）：所有同维度玩家都切这个机位；</li>
 *   <li>私人版（&lt;300）：只有监守者本人切机位；附近玩家仍能看到同一段动画，
 *       但他们保留自己的普通视角（可自由转头），也不吃硬控/黑暗。</li>
 * </ul>
 * 整段动画 155t 后由 {@link WardenAnimClient#tick()} 恢复玩家原镜头模式。
 */
@Mixin(Camera.class)
public abstract class WardenCameraMixin {

    @Shadow protected abstract void setPosition(Vec3 position);

    @Shadow protected abstract void setRotation(float yaw, float pitch);

    @Inject(method = "setup(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/world/entity/Entity;ZZF)V",
            at = @At("TAIL"))
    private void warden$resonanceCamera(BlockGetter level, Entity entity, boolean detached,
                                        boolean thirdPersonReverse, float partialTick, CallbackInfo ci) {
        if (Minecraft.getInstance().player == null) return;
        WardenAnimClient.CameraShot shot = WardenAnimClient.cameraShot(partialTick);
        if (shot == null) return;
        this.setPosition(shot.pos());
        // 私人版模型视角只挪位置，朝向保留玩家自己的视线（可自由转头）
        if (!shot.keepRotation()) {
            this.setRotation(shot.yaw(), shot.pitch());
        }
    }
}
