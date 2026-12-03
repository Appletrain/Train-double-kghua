package com.cowboymod.grenade.client;

import com.cowboymod.grenade.YuebingGrenade;
import com.cowboymod.knife.client.Clip;
import com.cowboymod.knife.client.ViewmodelSkin;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/**
 * 玥饼手雷的第一人称手持（3.4.90）—— 接进一一刃 / 一一圣刃 / kg 左轮同一套
 * {@code renderHandsWithItems} 视图模型链路，作者模型 + 四段动画原样播放。
 *
 * <h2>摆放口径：作者玩家空间 + 「手持」段第一人称抬臂（3.4.93）</h2>
 * 3.4.90/3.4.91 曾把整具模型恒定平移 {@code (0.03, 0.38, −0.30)} 格，好让「手持」段
 * 露在画面右下；用户实测驳回：手臂被抬到身体上方 0.38 格，和作者 bbmodel 里的相对位置
 * 完全不同。3.4.92 改成完全不加平移后，手臂回到身体上，但作者「手持」摆的是<b>垂手</b>
 * （x=20°），第一人称平视时整条手臂和月饼都在画面下方 —— 用户实测「手臂跟玥饼都不见了」。
 *
 * <p><b>为什么不能直接退回上游手持</b>：FPM 的 {@code vanillaHandsMode = "OFF"} 会在
 * {@code ItemInHandRenderer.renderArmWithItem} 的 HEAD 把整个原版第一人称手部取消
 * （见 {@code YiyiKnifeHandsMixin} 的说明），原版那条「手臂 + 物品」根本不会执行；
 * FPM 身体上的右臂和手上物品又被 {@code YiyiFirstPersonBodyMixin} /
 * {@code ItemInHandLayerMixin} 按本皮肤藏掉了。所以第一人称只能由我们这张视图模型来画。
 *
 * <p>3.4.93 起在<b>第一人称</b>给「手持」段加一个<b>绕右肩的抬臂旋转</b>
 * （{@link #HOLD_RAISE_DEG}，只旋转、不平移）：肩枢轴 {@code (0.3125, 1.375, 0)} 仍与
 * FPM 身体的肩膀逐位重合，手臂接在身体上，月饼落到画面右下。
 * 进「蓄力开始」段后，抬臂角在第一个关键帧（{@value #CHARGE_START_FADE}s）内线性放掉，
 * 与该段作者自己的 20° → 94° 抬臂无缝衔接；「蓄力持续 / 扔出 / 飞行 / 爆炸」以及
 * 第三人称完全按作者原样，一个字没动。
 *
 * <h2>为什么覆盖 {@link #ownsLocal}</h2>
 * 上游 {@code GrenadeItem.onStoppedUsing} 扔出当帧就把手上的 stack 扣掉了，0.5s 的「扔出」
 * 段手上是空的。默认实现只看主手物品，会让第一人称缺掉最后一段；这里改问
 * {@link YuebingAnimClient#poseOf}（它带扔出粘滞窗口），手上空了也继续画。
 *
 * <h2>与其它链路的分工</h2>
 * <ul>
 *   <li>第一人称：本皮肤 → {@code YiyiKnifeHandsMixin} 画整具模型（手臂用玩家自己的皮肤）；</li>
 *   <li>FPM 身体：`hidesRightArm` 默认 true → 藏掉身体右臂；手上那张物品模型由
 *       {@code ItemInHandLayerMixin} 的 {@code hideYiyiKnifeOnBody} 取消；</li>
 *   <li>第三人称：{@link YuebingThirdPerson}（同一段 clip，作者骨架原位置，不偏移）；
 *       <b>3.4.94 起只给本人看</b>（F5 自看），别人视角是上游静态模型 + 原版手臂。</li>
 * </ul>
 */
public final class YuebingViewmodel implements ViewmodelSkin {

    public static final YuebingViewmodel INSTANCE = new YuebingViewmodel();

    /** 右肩枢轴（作者模型空间，格；脚底原点）——与 {@code yuebing_grenade_hold.txt} 的 bone 0 逐位一致。 */
    private static final float SHOULDER_X = 0.3125F;
    private static final float SHOULDER_Y = 1.375F;
    private static final float SHOULDER_Z = 0.0F;
    /**
     * 「手持」段第一人称额外抬臂角（度）。作者原动画是垂手 20°，平视时在画面外；
     * 绕肩枢轴抬到 80°（20+60）后，手臂和月饼落在画面右下（{@code Temp/fp_raise_probe.py}：
     * 月饼 552/552 顶点可见，手臂 24/96〔单一皮肤模型 12/48〕）。
     */
    private static final float HOLD_RAISE_DEG = 60.0F;
    /** 抬臂角在「蓄力开始」段放掉的时长（秒）= 该段第一个关键帧（0.16667s）。 */
    private static final float CHARGE_START_FADE = 0.16667F;

    private YuebingViewmodel() {}

    @Override
    public String id() {
        return "yuebing_grenade";
    }

    @Override
    public boolean owns(ItemStack stack) {
        return YuebingGrenade.isYuebing(stack);
    }

    @Override
    public boolean ownsLocal(AbstractClientPlayer player) {
        if (player == null) return false;
        if (player.getMainHandItem().isEmpty()) {
            // 扔出粘滞窗口：上游已把 stack 扣空，但 0.5s 的扔出段还归我们画
            return YuebingAnimClient.poseOf(player, 0.0F) != null;
        }
        // 非空就只看物品本身：扔出去后立刻切到别的物品时，粘滞窗口不能让手雷
        // 继续霸占第一人称（否则会盖住刚切出来的剑/枪的视图模型）
        return YuebingGrenade.isYuebing(player.getMainHandItem());
    }

    @Override
    public Clip clip(AbstractClientPlayer player, float partialTick) {
        YuebingAnimClient.ModelPose pose = YuebingAnimClient.poseOf(player, partialTick);
        return pose == null ? null : new Clip(pose.model(), pose.t());
    }

    /**
     * 第一人称「手持」段的抬臂（3.4.93）：绕右肩的额外 X 旋转，肩点不动。
     *
     * <p>在 {@code renderHandsWithItems} 的相机空间里执行 —— 相机原点在眼睛，
     * 所以肩枢轴要减去<b>站姿眼高常量</b>（与 {@code YiyiKnifeRenderer} 的模型平移同一口径）。
     * 进「蓄力开始」段后线性放掉，交给作者自己的 20° → 94.4° 抬臂；
     * 其余所有段（蓄力持续 / 扔出 / 粘滞窗口）返回 0，完全按作者动画。
     */
    @Override
    public void firstPersonTransform(PoseStack poseStack, Clip clip) {
        float raise = holdRaise(clip);
        if (raise == 0.0F) return;
        float py = SHOULDER_Y - Player.STANDING_DIMENSIONS.eyeHeight();
        poseStack.translate(SHOULDER_X, py, SHOULDER_Z);
        poseStack.mulPose(Axis.XP.rotationDegrees(raise));
        poseStack.translate(-SHOULDER_X, -py, -SHOULDER_Z);
    }

    /** 当前片段该叠加的额外抬臂角（度）：手持 = 满额；蓄力开始 = 线性放到 0；其余 = 0。 */
    private static float holdRaise(Clip clip) {
        if (clip == null || clip.model() == null) return 0.0F;
        if (YuebingAnimClient.HOLD.equals(clip.model())) {
            return HOLD_RAISE_DEG;
        }
        if (YuebingAnimClient.CHARGE_START.equals(clip.model())) {
            float u = clip.time() / CHARGE_START_FADE;
            return HOLD_RAISE_DEG * Math.max(0.0F, 1.0F - u);
        }
        return 0.0F;
    }
}
