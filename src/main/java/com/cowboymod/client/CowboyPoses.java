package com.cowboymod.client;

import com.cowboymod.grenade.client.YuebingAnimClient;
import com.cowboymod.knife.KgRevolver;
import com.cowboymod.knife.KgSword;
import com.cowboymod.knife.NewYearRevolver;
import com.cowboymod.knife.YiyiBlade;
import com.cowboymod.knife.YiyiHolyBlade;
import com.cowboymod.knife.client.Clip;
import com.cowboymod.knife.client.KgRevolverAnim;
import com.cowboymod.knife.client.KgRevolverThirdPerson;
import com.cowboymod.knife.client.NewYearRevolverAnim;
import com.cowboymod.knife.client.NewYearRevolverThirdPerson;
import com.cowboymod.knife.client.KgSwordAnim;
import com.cowboymod.knife.client.KgSwordThirdPerson;
import com.cowboymod.knife.client.ViewmodelSkin;
import com.cowboymod.knife.client.YiyiBladeActionClient;
import com.cowboymod.knife.client.YiyiBladeAnim;
import com.cowboymod.knife.client.YiyiBladeThirdPerson;
import com.cowboymod.knife.client.YiyiFirstPersonCompat;
import com.cowboymod.knife.client.YiyiHolyBladeAnim;
import com.cowboymod.knife.client.YiyiHolyBladeThirdPerson;
import com.cowboymod.knife.client.YiyiKnifeRenderer;
import com.cowboymod.modifier.CowboyModifiers;
import com.cowboymod.modifier.ModifierUtil;
import com.cowboymod.warden.WardenItems;
import com.cowboymod.warden.client.WardenAnimClient;
import com.kghua.npcai.data.NpcModelData;
import io.wifi.starrailexpress.contract.client.PlayerPoseRenderRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.player.AbstractClientPlayer;

final class CowboyPoses {
    private CowboyPoses() {}
    private static final float[] ROTATION = new float[3];
    private static final double[] SCRATCH = new double[3];

    static void register() {
        PlayerPoseRenderRegistry.ARM_POSE.register((player, hand, current) ->
                player.getItemInHand(hand).is(WardenItems.WARDEN_ARM) ? HumanoidModel.ArmPose.EMPTY : current);
        PlayerPoseRenderRegistry.AFTER_SETUP.register((model, entity, walk, speed, age, yaw, pitch) -> {
            if (!(entity instanceof AbstractClientPlayer player)) return;
            warden(model, player, age);
            yuebing(model, player, age);
            revolver(model, player, age);
            newYearRevolver(model, player, age);
            sword(model, player, age);
            blade(model, player, age);
            holyBlade(model, player, age);
            giant(model, player);
            hideCoveredArms(model, player);
        });
    }

    /** Mojmap model rotations have opposite X and Y signs to the animation tracks. */
    private static void apply(ModelPart arm, ModelPart sleeve, NpcModelData.Model model, String boneName, float time) {
        int id = YiyiKnifeRenderer.boneId(model, boneName);
        if (id < 0 || arm == null) return;
        java.util.Arrays.fill(ROTATION, 0F);
        NpcModelData.sampleTrack(model.track(id, NpcModelData.CHAN_ROT), time, ROTATION, SCRATCH);
        var bone = model.bones()[id];
        arm.xRot = -(float) Math.toRadians(ROTATION[0] + bone.staticRotX());
        arm.yRot = -(float) Math.toRadians(ROTATION[1] + bone.staticRotY());
        arm.zRot = (float) Math.toRadians(ROTATION[2] + bone.staticRotZ());
        if (sleeve != null) {
            sleeve.xRot = arm.xRot;
            sleeve.yRot = arm.yRot;
            sleeve.zRot = arm.zRot;
        }
    }

    private static void revolver(PlayerModel<?> self, AbstractClientPlayer player, float age) {
        if (!KgRevolverThirdPerson.enabled) return;
        if (!KgRevolver.isKgRevolver(player.getMainHandItem())) return;

        // 渲染插值 = age − tickCount（原版 LivingEntityRenderer 就是这么算的）。
        // 物品渲染层拿不到 partialTick，这里每帧存一份给 KgRevolverThirdPerson 用。
        float partialTick = age - player.tickCount;
        KgRevolverAnim.setPartialTick(player.getId(), partialTick);

        NpcModelData.Model model = NpcModelData.get(KgRevolverAnim.model(player));
        if (model.isEmpty()) return;
        float t = KgRevolverAnim.time(player, partialTick);

        apply(self.rightArm, self.rightSleeve, model, "Right Arm", t);
        apply(self.leftArm, self.leftSleeve, model, "Left Arm", t);
    }

    private static void newYearRevolver(PlayerModel<?> self, AbstractClientPlayer player, float age) {
        if (!NewYearRevolverThirdPerson.enabled) return;
        if (!NewYearRevolver.isNewYear(player.getMainHandItem())) return;

        float partialTick = age - player.tickCount;
        NewYearRevolverAnim.setPartialTick(player.getId(), partialTick);

        NpcModelData.Model model = NpcModelData.get(NewYearRevolverAnim.model(player));
        if (model.isEmpty()) return;
        float t = NewYearRevolverAnim.time(player, partialTick);

        apply(self.rightArm, self.rightSleeve, model, "Right Arm", t);
        apply(self.leftArm, self.leftSleeve, model, "Left Arm", t);
    }

    private static void sword(PlayerModel<?> self, AbstractClientPlayer player, float age) {
        if (!KgSwordThirdPerson.enabled) return;
        if (!KgSword.isKgSword(player.getMainHandItem())) return;

        // 渲染插值 = age − tickCount（原版 LivingEntityRenderer 就是这么算的）。
        // 物品渲染层拿不到 partialTick，这里每帧存一份给 KgSwordThirdPerson 用。
        float partialTick = age - player.tickCount;
        KgSwordAnim.setPartialTick(player.getId(), partialTick);

        NpcModelData.Model model = NpcModelData.get(KgSwordAnim.model(player));
        if (model.isEmpty()) return;
        float t = KgSwordAnim.time(player, partialTick);

        apply(self.rightArm, self.rightSleeve, model, "Right Arm", t);
        apply(self.leftArm, self.leftSleeve, model, "Left Arm", t);
    }

    private static void blade(PlayerModel<?> self, AbstractClientPlayer player, float age) {
        if (!YiyiBladeThirdPerson.enabled) return;
        if (!YiyiBlade.isYiyiBlade(player.getMainHandItem())) return;
        if (!YiyiBladeActionClient.enabled(player)) return;

        // 渲染插值 = age − tickCount（原版 LivingEntityRenderer 就是这么算的）。
        float partialTick = age - player.tickCount;
        YiyiBladeAnim.setPartialTick(player.getId(), partialTick);

        NpcModelData.Model model = NpcModelData.get(YiyiBladeAnim.model(player));
        if (model.isEmpty()) return;
        Clip clip = YiyiBladeAnim.clip(player, partialTick);
        if (clip == null) return;

        apply(self.rightArm, self.rightSleeve, model, "Right_Arm", clip.time());
        // 左手不绑（用户明确要求：一一刃的左手没有修改，保持正常手）
    }

    private static void holyBlade(PlayerModel<?> self, AbstractClientPlayer player, float age) {
        if (!YiyiHolyBladeThirdPerson.enabled) return;
        if (!YiyiHolyBlade.isYiyiHolyBlade(player.getMainHandItem())) return;

        float partialTick = age - player.tickCount;
        YiyiHolyBladeAnim.setPartialTick(player.getId(), partialTick);

        NpcModelData.Model model = NpcModelData.get(YiyiHolyBladeAnim.model(player));
        if (model.isEmpty()) return;
        Clip clip = YiyiHolyBladeAnim.clip(player, partialTick);
        if (clip == null) return;

        apply(self.rightArm, self.rightSleeve, model, "Right_Arm", clip.time());
        apply(self.leftArm, self.leftSleeve, model, "Left_Arm", clip.time());
    }

    private static void yuebing(PlayerModel<?> self, AbstractClientPlayer player, float age) {
        if (!com.cowboymod.grenade.client.YuebingThirdPerson.enabled) return;
        // 3.4.94：第三人称手臂动画只给本人（F5 自看）；别人视角保持原版手臂
        if (player != Minecraft.getInstance().player) return;
        // 第一人称（FPM 画本地身体）：手臂也让路，FP 表现与 3.4.88 完全一致
        if (YiyiFirstPersonCompat.renderingLocalBody(player)) return;

        // 渲染插值 = age − tickCount（原版 LivingEntityRenderer 就是这么算的）。
        // 物品渲染层拿不到 partialTick，这里每帧存一份给 YuebingThirdPerson 用。
        float partialTick = age - player.tickCount;
        YuebingAnimClient.setPartialTick(player.getId(), partialTick);

        YuebingAnimClient.ModelPose pose = YuebingAnimClient.poseOf(player, partialTick);
        if (pose == null) return;

        NpcModelData.Model model = NpcModelData.get(pose.model());
        if (model.isEmpty()) return;

        apply(self.rightArm, self.rightSleeve, model, "Right Arm", pose.t());
    }

    private static void warden(PlayerModel<?> self, AbstractClientPlayer player, float age) {
        // 特殊形态（3.4.29）：手不抬了——手臂悬浮在玩家旁边，挥击动画由
        // WardenFistRenderer 用烘焙模型的上勾拳播放；原版双臂保持常态。
        if (com.cowboymod.warden.WardenArmForm.hasSpecialArm(player)) return;
        Float deg = WardenAnimClient.attackArmDeg(player, age);
        if (deg == null) return;

        float xRot = -(float) Math.toRadians(deg);
        self.rightArm.xRot = xRot;
        self.leftArm.xRot = xRot;
        self.rightArm.yRot = 0F;
        self.leftArm.yRot = 0F;
        self.rightArm.zRot = 0F;
        self.leftArm.zRot = 0F;
        self.rightSleeve.xRot = xRot;
        self.leftSleeve.xRot = xRot;
        self.rightSleeve.yRot = 0F;
        self.leftSleeve.yRot = 0F;
        self.rightSleeve.zRot = 0F;
        self.leftSleeve.zRot = 0F;
    }

    private static void hideCoveredArms(PlayerModel<?> self, AbstractClientPlayer player) {
        ViewmodelSkin skin = YiyiFirstPersonCompat.localBodySkin(player);
        if (skin == null) return;
        if (skin.hidesRightArm()) {
            self.rightArm.visible = false;
            self.rightSleeve.visible = false;
        }
        if (skin.hidesLeftArm()) {
            self.leftArm.visible = false;
            self.leftSleeve.visible = false;
        }
    }

    private static final float HEAD_SCALE = 1.5F;
    private static final float LIMB_THICKNESS_SCALE = 1.5F;

    private static void giant(PlayerModel<?> self, AbstractClientPlayer player) {
        resetScale(self);
        if (!ModifierUtil.has(player, CowboyModifiers.GIGANTISM)) return;

        switch (Math.floorMod(player.getUUID().hashCode(), 5)) {
            case 0 -> {
                scaleHead(self.head);
                resetScale(self.hat);
            }
            case 1 -> {
                thicken(self.leftArm);
                resetScale(self.leftSleeve);
            }
            case 2 -> {
                thicken(self.rightArm);
                resetScale(self.rightSleeve);
            }
            case 3 -> {
                thicken(self.leftLeg);
                resetScale(self.leftPants);
            }
            default -> {
                thicken(self.rightLeg);
                resetScale(self.rightPants);
            }
        }
    }

    private static void resetScale(PlayerModel<?> model) {
        resetScale(model.head);
        resetScale(model.hat);
        resetScale(model.body);
        resetScale(model.jacket);
        resetScale(model.rightArm);
        resetScale(model.rightSleeve);
        resetScale(model.leftArm);
        resetScale(model.leftSleeve);
        resetScale(model.rightLeg);
        resetScale(model.rightPants);
        resetScale(model.leftLeg);
        resetScale(model.leftPants);
    }

    private static void resetScale(ModelPart part) {
        if (part == null) return;
        part.xScale = 1.0F;
        part.yScale = 1.0F;
        part.zScale = 1.0F;
    }

    /** 头：三轴等比放大。 */
    private static void scaleHead(ModelPart part) {
        if (part == null) return;
        part.xScale = HEAD_SCALE;
        part.yScale = HEAD_SCALE;
        part.zScale = HEAD_SCALE;
    }

    /** 手臂 / 腿：只放大轮廓（x/z），长度方向 y 保持 1。 */
    private static void thicken(ModelPart part) {
        if (part == null) return;
        part.xScale = LIMB_THICKNESS_SCALE;
        part.yScale = 1.0F;
        part.zScale = LIMB_THICKNESS_SCALE;
    }
}
