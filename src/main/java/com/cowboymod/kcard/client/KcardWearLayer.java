package com.cowboymod.kcard.client;

import com.cowboymod.kcard.KcardVariant;
import com.cowboymod.kcard.KcardWearComponent;
import com.cowboymod.knife.client.YiyiFirstPersonCompat;
import com.mojang.blaze3d.systems.RenderSystem;
import io.wifi.starrailexpress.hat.HatEquipmentApi;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.PlayerSkin;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.HumanoidArm;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.UUID;

/**
 * 佩戴的K卡渲染层（fabric-rendering-v1 的 {@code LivingEntityFeatureRendererRegistrationCallback} 注册，
 * 零 mixin；见 {@link KcardClient#init()}）。
 *
 * <p>M5.5 重写（用户实机反馈）：锚点不再手调，而是**逐字复刻原版第三人称手持链、再叠加演示模型
 * （kcard-pose-pack 的 thirdperson_righthand display）**：
 * <pre>
 *   translateToHand(RIGHT) / body+臂架补偿
 *     → X(−90) → Y(180) → T(1/16, 0.125, −0.625)        ← 原版链（ItemInHandLayer#renderArmWithItem，javap 实证）
 *     → demo translate → demo rotation → demo scale       ← 用户 Blockbench 定稿（数值直写，见下方常量）
 *     → [wearScaleMul 可选] → T(−0.5,−0.5,−0.5)           ← 卡片中心 (0.5,0.5,0.5) 归零（与展示屏同约定）
 * </pre>
 *
 * <p>三槽差异只在「挂点 + demo 三元组」：
 * <ul>
 *   <li>手腕/肩膀 = {@code model.translateToHand(HumanoidArm.RIGHT)}——自动含瘦臂修正（javap 实证：
 *       slim 时右臂 pivot.x+0.5px 后再 translateAndRotate），删除旧版手写 slim 偏移表；
 *       肩膀另有 {@link #SHOULDER_SLIM_PUSH} 瘦臂贴平补偿（修复批三：「往手臂/身体方向」+0.5px）；</li>
 *   <li>胸口 = {@code model.body.translateAndRotate} 后补到「垂手时右手臂架」的位置 (−5+Δslim, 2+Δslim, 0)px
 *       （宽臂臂架 pivot (−5,2,0)、瘦臂 (−5,2.5,0)——javap 实证 createMesh）——卡片贴合躯干、不跟手臂。</li>
 * </ul>
 *
 * <p>朝向（M5.5-修复批重解）：demo rotation 若逐字直落，在 rotationXYZ 真实语义下
 * （R = Rx·Ry·Rz，**Rz 最先作用于模型**；= 原版 {@code ItemTransform.apply}，JOML 1.10.5
 * 源码 + javap 双实证）卡面会朝 +Z（角色背后）、肩膀朝 +X（臂内）且上下颠倒——即实机
 * 「卡背对着外面」的根因。修复 = 在演示旋转上叠加最终系**竖直轴 180° 翻转**（卡片原地
 * 反转、卡面外翻、卡顶不再颠倒），反解等价角：手腕/胸口 (90,180,0)、肩膀 (0,90,90)。
 * 卡面落点不随旋转改变（链尾 T(−0.5) 把卡片中心恰钉在 demo translate 锚点）→
 * translation/scale 全保留演示值，「用户当时设置的位置」逐值不变。
 * 不走 {@code ItemTransform} 反序列化：其 translate → rotationXYZ → scale 与直写常量逐值等价
 * （Deserializer 的 clamp 是 ×0.0625 后的 ±5 **块**单位，演示值根本够不着），直写免一层解析
 * 且与 Blockbench 所见一致。
 *
 * <p>uView 求值器按投影自动切换（免除本层外任何状态）：GUI 正交（浏览界面/原版背包人模）→
 * {@code viewFromLocalToScreen}；世界透视（第三人称/他人视角）→ {@code viewFromWorldPose}。
 * Iris 不改投影矩阵，兼容。
 *
 * <p>试戴覆盖：{@link KcardWearPreview} 在人模预览渲染期间设置覆盖（渲染线程局部），
 * 仅对本机玩家生效——预览「点卡试戴」即由此实现；其余一律读 CCA 组件（服务端权威）。
 *
 * <p>隐身同步（10-12，用户实机：玩家隐身后 K卡还挂在外面）：世界路径下玩家隐身（任何来源）
 * → 整层跳过，配饰与本体一起不可见；GUI 语境（正交投影）与试戴预览不受影响。
 *
 * <p>身份跟随（10-24 用户口径：与皮肤/帽子系统一样）：变形者、JEB_、分裂人格等改变显示身份时，
 * 佩戴的K卡改为显示「显示身份那个人」的卡。显示身份解析直接调 SRE 帽子系统同一入口
 * {@link HatEquipmentApi#resolveDisplayedOwnerUuid}；对方佩戴数据来自服务端全服广播
 * （{@link KcardWearClientCache}，与 SRE 帽子缓存的全局广播同款），因此对方是否在追踪范围内无关。
 */
public class KcardWearLayer extends RenderLayer<AbstractClientPlayer, PlayerModel<AbstractClientPlayer>> {

    // demo display 常量（9 个数）：tx,ty,tz = 1/16 格；rx,ry,rz = 度；sx,sy,sz = 缩放。
    // 来源 = 用户定稿演示模型 kcard-pose-pack/.../models/item/{手腕位置,胸口位置,肩膀位置}.json
    // 的 thirdperson_righthand：translation/scale 逐值保留（落点=演示设定）；rotation 为重解值
    // （类注「朝向」：演示姿态叠加竖直轴 180° 翻转的等价角——手腕/胸口 (90,180,0)、肩膀 (0,90,90)）。
    private static final float[] WEAR_WRIST    = {    0f, 0.25f,  3.5f, 90f, 180f,  0f, 0.15f, 0.15f, 0.55f};
    private static final float[] WEAR_CHEST    = {   -8f, 0.25f,    9f, 90f, 180f,  0f, 0.15f, 0.15f, 0.55f};
    private static final float[] WEAR_SHOULDER = { 2.25f,   -2f, 8.75f,  0f,  90f, 90f, 0.18f, 0.18f, 0.55f};

    /**
     * 肩膀槽瘦臂贴平补偿（修复批三 · 实机四批「把卡的位置往手臂，也就是身体那边移动」）：+x 0.5px。
     *
     * <p>瘦臂右臂盒窄 1px（外表面 −7 vs 宽臂 −8；createMesh javap），而 translateToHand 的瘦臂修正
     * 只把臂架挪 +0.5px → demo 锚点相对臂架的恒定偏移（−3.25px）在瘦臂上贴体距离多出 0.5px
     * （离双层皮肤面 0.75px，实机看到的「一点点距离」；腕/胸的 z 向贴体不受臂宽影响、始终 0.25px）。
     * 补足 0.5px 后瘦臂落点 (−7.25, 3.75, 0)：中心=双层皮肤面、卡面外凸 0.088px、内侧离体表
     * 0.162px——与宽臂/腕/胸完全同一贴体公式。宽臂不补（锚点已贴平，再推 0.088px 即与双层皮肤
     * z-fight）；满 1px（口述量）连卡面都会沉进皮肤 → 深度测试下整卡不可见，物理上取不到。
     */
    private static final float SHOULDER_SLIM_PUSH = 0.5f;

    public KcardWearLayer(RenderLayerParent<AbstractClientPlayer, PlayerModel<AbstractClientPlayer>> parent) {
        super(parent);
    }

    @Override
    public void render(PoseStack pose, MultiBufferSource buffers, int light, AbstractClientPlayer player,
                       float limbSwing, float limbSwingAmount, float partialTick, float ageInTicks,
                       float netHeadYaw, float headPitch) {
        KcardVariant variant;
        int slot;
        if (KcardWearPreview.overrideAppliesTo(player)) {
            variant = KcardWearPreview.overrideVariant();
            slot = KcardWearPreview.overrideSlot();
        } else {
            // 身份跟随（10-24 用户口径：与皮肤/帽子系统一致）——变形者 Morphling、JEB_ 打乱、
            // 分裂人格、入殓师/剥皮者/Amon 等一切「显示成另一个人」的状态，都戴**显示身份那个人**的卡。
            // 解析入口直接复用 SRE 帽子系统的同一函数（默认解析器覆盖上述全部来源），
            // 对方数据来自服务端全服广播缓存（KcardWearClientCache）——即使对方不在追踪范围/实体列表也能取到。
            UUID shownOwner = HatEquipmentApi.resolveDisplayedOwnerUuid(player);
            if (shownOwner != null && !shownOwner.equals(player.getUUID())) {
                KcardWearClientCache.Wear shown = KcardWearClientCache.get(shownOwner);
                if (shown == null) return; // 显示身份没戴卡（或缓存未到）→ 不画；绝不回退成本人的卡
                variant = shown.variant();
                slot = shown.slot();
            } else {
                KcardWearComponent c = KcardWearComponent.KEY.getNullable(player);
                if (c == null || !c.wearing()) return;
                variant = c.variant();
                slot = c.slot();
            }
            // 隐身同步（2026-10-12 用户实机：玩家隐身时佩戴的K卡还挂在外面暴露位置）：世界渲染
            // 路径下玩家隐身 → 整层跳过，配饰与本体一起不可见。本体可见性由 LivingEntityRenderer
            // 判定（isInvisible → 不画模型），本层是独立渲染层、默认无视隐身，故在此显式补同款判断。
            // isInvisible() 覆盖一切来源（隐身药水 / 指令 / 其他 mod 的隐身旗标）且效果期全程为真；
            // 逐帧判定无状态 → 效果结束当帧自动恢复可见。GUI 语境（正交投影：背包人模）不隐藏——
            // 那里与「世界里的可观察性」无关；试戴预览（仅 GUI 生效）本就走上面的 overrideAppliesTo 分支。
            if (!isGuiProjection() && player.isInvisible()) return;
        }
        if (variant == null) return;

        // 3.4.88 用户需求 6：第一人称（FPM 画本地身体）时，手腕/肩膀卡会贴在上游手臂的
        // 静态位置上，而自定义视图模型的手臂是另一套骨架 → 看起来「不在手臂上」。
        // 直接在这个语境下隐藏手臂槽的卡；胸口卡挂躯干、不跟手臂，保留。
        // 第三人称由 YiyiBladeArmMixin / YiyiHolyBladeArmMixin 摆好手臂后自然贴合，
        // 不进这条分支（hidesLocalBody 只对本地玩家 + FPM 画身体时为真）。
        if (!isGuiProjection()
                && slot != KcardWearComponent.SLOT_CHEST
                && YiyiFirstPersonCompat.hidesLocalBody(player)) {
            return;
        }

        ResourceLocation front = KcardTextures.front(variant);
        if (front == null) return; // 素材缺失：不画（KcardTextures 已 WARN 过一次）
        ResourceLocation back = KcardTextures.back(variant.back());
        if (back == null) back = front;

        PlayerModel<AbstractClientPlayer> model = getParentModel();
        boolean slim = player.getSkin().model() == PlayerSkin.Model.SLIM;
        float[] xform;
        float[] nudge = KcardClient.wearNudge(slot);

        pose.pushPose();
        try {
            if (slot == KcardWearComponent.SLOT_CHEST) {
                // 胸口：挂 body（跟随躯干/潜行/转身，不跟手臂）——位置补到「垂手时右手臂架」
                // （宽臂 (−5,2,0)、瘦臂 (−5,2.5,0) + translateToHand 的 x+0.5 修正 = (−4.5,2.5,0)）
                model.body.translateAndRotate(pose);
                pose.translate((-5f + (slim ? 0.5f : 0f)) / 16f, (2f + (slim ? 0.5f : 0f)) / 16f, 0f);
                xform = WEAR_CHEST;
            } else {
                // 手腕/肩膀：原版手持锚点（translateToHand 自动含瘦臂修正）
                model.translateToHand(HumanoidArm.RIGHT, pose);
                xform = (slot == KcardWearComponent.SLOT_SHOULDER) ? WEAR_SHOULDER : WEAR_WRIST;
                if (slot == KcardWearComponent.SLOT_SHOULDER && slim) {
                    pose.translate(SHOULDER_SLIM_PUSH / 16f, 0f, 0f); // 修复批三：瘦臂贴平（见常量注释）
                }
            }
            pose.translate(nudge[0] / 16f, nudge[1] / 16f, nudge[2] / 16f);

            // ── 原版第三人称手持链（右手 f=+1；javap 实证）──
            pose.mulPose(Axis.XP.rotationDegrees(-90f));
            pose.mulPose(Axis.YP.rotationDegrees(180f));
            pose.translate(1f / 16f, 0.125f, -0.625f);
            // ── demo（Blockbench 定稿）display：translate → rotationXYZ（度→弧度）→ scale ──
            pose.translate(xform[0] / 16f, xform[1] / 16f, xform[2] / 16f);
            pose.mulPose(new Quaternionf().rotationXYZ(
                (float) Math.toRadians(xform[3]), (float) Math.toRadians(xform[4]), (float) Math.toRadians(xform[5])));
            pose.scale(xform[6], xform[7], xform[8]);
            float mul = KcardClient.wearScaleMul();
            if (mul != 1f) pose.scale(mul, mul, mul);
            pose.translate(-0.5f, -0.5f, -0.5f); // 卡片中心归零

            if (KcardClient.dynamicEnabled() && KcardClient.shader() != null) {
                KcardHoloRenderer.drawHolo(pose, variant, front, back, viewVector(pose),
                    false,                       // 世界路径不叠加自动缓摆（真实相机运动已足够）
                    light, OverlayTexture.NO_OVERLAY,
                    true);                       // 世界路径保留侧边条（M2.8 口径）
            } else {
                KcardHoloRenderer.drawStatic(pose, buffers, front, back, light, OverlayTexture.NO_OVERLAY);
            }
        } catch (Throwable t) {
            KcardClient.reportRenderFailure(t); // 复用熔断：连续异常 → 本局回退静态
        } finally {
            pose.popPose();
        }
    }

    /** 正交投影判定：GUI 语境（浏览界面/试戴预览/原版背包人模）为 true，世界（第三人称/他人视角）为 false。 */
    private static boolean isGuiProjection() {
        Matrix4f proj = RenderSystem.getProjectionMatrix();
        return Math.abs(proj.m32()) < 1e-3f && Math.abs(proj.m33() - 1f) < 1e-3f;
    }

    /** 正交（GUI 语境）用屏内求值器；透视（世界）用相机位置求值器。 */
    private static Vector3f viewVector(PoseStack pose) {
        return isGuiProjection() ? KcardHoloRenderer.viewFromLocalToScreen(pose) : KcardHoloRenderer.viewFromWorldPose(pose);
    }
}
