package com.cowboymod.mixin.client;

import com.cowboymod.knife.client.ViewmodelSkin;
import com.cowboymod.knife.client.YiyiFirstPersonCompat;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 第一人称 + FirstPersonModel：藏掉身体上被我们接管的手臂（3.4.68）。
 *
 * <p>FPM 在第一人称画的是本地玩家的<b>整具身体</b>。我们从 {@code renderHandsWithItems}
 * 按作者的玩家空间<b>连手臂一起</b>画（作者要求「手臂也算在动画里，要与武器相搭配」，
 * 手臂用玩家自己的皮肤），所以身体上那条原版手臂必须藏掉，否则同一条胳膊会出现两次、
 * 姿态还互相对不上。
 *
 * <p><b>藏哪几条由皮肤声明</b>（3.4.72）：一一刃 → 只藏右臂 + 右袖套，
 * 左臂照旧，转身/跑动时仍有身体感；一一圣刃是双手握棒 → 左右臂都藏。
 *
 * <p>作用域由 {@link YiyiFirstPersonCompat#localBodySkin} 限定：只有「FPM 正在画本地玩家 +
 * 主手被某个自定义手持皮肤接管」才动手，别人身上、第三人称、没装 FPM 一律不受影响。
 *
 * <p>{@code priority = 3000}：与上游 {@code FirstPersonBodyArmsMixin} 同档，
 * 保证晚于 FPM 自己的模型处理执行（FPM 会改可见性）。
 */
@Mixin(value = PlayerModel.class, priority = 3000)
public abstract class YiyiFirstPersonBodyMixin extends HumanoidModel<LivingEntity> {

    @Shadow @Final public ModelPart leftSleeve;
    @Shadow @Final public ModelPart rightSleeve;

    protected YiyiFirstPersonBodyMixin(ModelPart root) {
        super(root);
    }

    @Inject(method = "setupAnim(Lnet/minecraft/world/entity/LivingEntity;FFFFF)V", at = @At("TAIL"))
    private void cowboy$hideYiyiKnifeArm(LivingEntity entity, float limbSwing, float limbSwingAmount,
                                         float age, float yaw, float pitch, CallbackInfo ci) {
        if (!(entity instanceof Player player)) return;
        ViewmodelSkin skin = YiyiFirstPersonCompat.localBodySkin(player);
        if (skin == null) return;
        if (skin.hidesRightArm()) {
            this.rightArm.visible = false;
            this.rightSleeve.visible = false;
        }
        if (skin.hidesLeftArm()) {
            this.leftArm.visible = false;
            this.leftSleeve.visible = false;
        }
    }
}
