package com.cowboymod.knife.client;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.Collections;
import java.util.Map;

/**
 * 「第一人称自定义手持」皮肤的通用接口（3.4.72）。
 *
 * <p>这里把「判定哪件物品 / 现在画哪一段 / 哪些贴图要逐帧偏移 / 身体上藏哪条胳膊」
 * 抽成接口，一一刃与一一圣刃各自实现一份；渲染链路本身（{@link YiyiKnifeRenderer}）
 * 一个字都不用为皮肤改动。
 *
 * <p>实现者只需描述「我是谁、什么时候画什么」，摆放口径统一由
 * {@code 作者站姿玩家空间 T(0, −1.62, 0)}（常量站姿眼高，不随潜行/体型变化）决定
 * （见 {@link YiyiKnifeRenderer}）。
 */
public interface ViewmodelSkin {

    /** 日志/调试用 id。 */
    String id();

    /** 这件物品是不是我（物品类型 + 皮肤名双重判定）。 */
    boolean owns(ItemStack stack);

    /**
     * 这个玩家此刻是不是该由我接管第一人称；默认就看他主手是不是 {@link #owns}。
     *
     * <p>需要「手上已经没有物品、但动画还没播完」的皮肤（玥饼手雷：上游
     * {@code GrenadeItem.onStoppedUsing} 扔出当帧就把 stack 扣掉了，0.5s 扔出段手上是空的）
     * 覆盖它，否则第一人称会缺掉最后一段。
     */
    default boolean ownsLocal(AbstractClientPlayer player) {
        return player != null && owns(player.getMainHandItem());
    }

    /**
     * 此刻该画哪一段；不该画（不是本地玩家 / 正在开镜 / 手上不是我的皮肤）返回 {@code null}。
     *
     * @param partialTick 渲染插值，用于把状态机的 tick 时间补成连续的秒
     */
    Clip clip(AbstractClientPlayer player, float partialTick);

    /** 需要逐帧偏移 v 的贴图 → 帧数/帧率；不需要的皮肤返回空表。 */
    default Map<ResourceLocation, FrameTex> animatedTextures() {
        return Collections.emptyMap();
    }

    /** 第一人称 + FPM 时，要不要藏掉身体模型上的右臂（我们自己在画）。 */
    default boolean hidesRightArm() {
        return true;
    }

    /** 同上，左臂。双手握持的皮肤（球棒）要一起藏。 */
    default boolean hidesLeftArm() {
        return false;
    }

    /**
     * 原版挥击叠加的支点（相机空间，格）；{@code null} = 不叠加。
     *
     * <p>动画本身已经含挥击的皮肤（一一圣刃的「挥动球棒」）必须返回 null，
     * 否则原版 {@code getAttackAnim} 会和作者的关键帧叠成两倍幅度。
     */
    default float[] extraSwingPivot() {
        return null;
    }

    /**
     * 枪口烟雾/火光（钉在某个骨骼的枢轴上）；没有枪口特效的皮肤返回 {@code null}。
     *
     * <p>只有<b>当前这一段</b>该有特效时才返回非空（kg 左轮：只有「开枪」段）。
     */
    default MuzzleFx muzzleFx(Clip clip) {
        return null;
    }

    /**
     * 第一人称的额外摆位（相机空间，视角晃动之后、渲染模型之前；原点在眼睛）。
     *
     * <p>默认什么都不做：作者的动画本来就按玩家骨架摆好，肩枢轴与 FPM 身体的肩膀重合。
     * 只有「作者动画在画面里看不见」的皮肤才需要覆盖它。
     *
     * <p>玥饼手雷 3.4.93 起用它给「手持」段加一个<b>绕右肩的抬臂旋转</b>
     * （见 {@link com.cowboymod.grenade.client.YuebingViewmodel}）：作者摆的是垂手，
     * 第一人称平视时整条手臂在画面下方；抬进视野后，进「蓄力开始」段再线性放掉。
     * <b>只旋转、不平移</b>——肩点仍钉在身体上，不会像 3.4.90 的整具平移那样把手抬到身体上方。
     */
    default void firstPersonTransform(PoseStack poseStack, Clip clip) {
    }

    /**
     * 第一人称整具模型在相机空间的额外平移（格）；{@code null} = 作者原位。
     *
     * <p>默认不偏移：作者的动画本来就按玩家骨架摆好，肩枢轴与 FPM 身体的肩膀重合。
     * 3.4.90/3.4.91 的玥饼手雷曾用它把整具模型抬高 0.38 格，实机被用户驳回
     * （手臂悬在身体上方，与作者动画的相对位置不符），3.4.92 起已改回 {@code null}。
     * 这个钩子保留给将来「作者动画确实不在玩家空间」的皮肤，<b>只平移，不旋转不缩放</b>。
     */
    default float[] firstPersonOffset() {
        return null;
    }
}
