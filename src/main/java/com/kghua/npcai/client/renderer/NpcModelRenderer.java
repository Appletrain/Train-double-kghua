package com.kghua.npcai.client.renderer;

import com.kghua.npcai.block.NpcModelBlock;
import com.kghua.npcai.block.NpcModelBlockEntity;
import com.kghua.npcai.data.NpcModelData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Quaternionf;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 模型 NPC 渲染器（S3）：画烘焙四边形动画人物（数据 {@link NpcModelData}，
 * 源 {@code assets/western_cowboy/npc_model.txt}，烘焙自 玩手机摸鱼.bbmodel）。
 *
 * <p>求值规则（与烘焙器 bake_npc_model.py / 离线预览 preview_npc_model.py 逐项同一规则）：
 * <pre>
 *   local(骨) = T(pos×POS_UNIT) · T(pivot) · R · S · T(−pivot)；world = parent · local（DFS 递归 PoseStack）
 *   R = Rz·Ry·Rx（Rx 最先作用）= {@code Quaternionf().rotationZYX(z, y, x)}——2026-10-06 手机姿态
 *   修复（源码取证）：Blockbench {@code Format.euler_order} 默认 'ZYX'（js/io/format.ts:717）、
 *   free 格式无覆盖（js/formats/generic.ts），骨骼 mesh 设 {@code rotation.order = Format.euler_order}
 *   （group.js:628）后 displayRotation 按该序把关键帧欧拉角加到对象（timeline_animators.js:375-400）；
 *   旧码 XYZ 致实机反馈「手机应横着在手上，游戏里却不对」——JOML 探针实证 rotationZYX(z,y,x)≡Rz·Ry·Rx，
 *   手机长轴由近竖直 (0.18,0.91,-0.37) 转正为水平 (-0.95,-0.28,-0.14)（渲染前后同帧对照）；
 *   通道求值 = Blockbench 5.2.1 精确复刻（任一侧 catmullrom→样条、loop 邻位替代、eps 吸附、
 *   非环绕端点保持；规则详表见 {@link NpcModelData} 类注释）；
 *   position 通道值单位=px（×{@link NpcModelData#POS_UNIT}）。
 * </pre>
 *
 * <p>时间：{@code t = NpcModelData.animTime(gameTime, partialTick)}——double 求和先于取模
 * （防 gameTime 超 2²⁴ ticks 后 tickDelta 被 float 吞掉、动画降 20Hz 台阶）；
 * 不随机错相（PHASE_SECONDS=0，全部 NPC 从动画起点播放——源文件语义）。
 *
 * <p>朝向：模型正面 −z → {@code rotateY(180° − facing.toYRot())}（与网站方块同款；与展示柜的
 * −toYRot 差 180°，勿照抄）。渲染类型 entityCutoutNoCull（doubleSided 观感 + QUADS 顶点模式）。
 */
public class NpcModelRenderer implements BlockEntityRenderer<NpcModelBlockEntity> {

    /**
     * 3.4.47：RenderType 按纹理缓存。1.21.1 的 {@code RenderType.entityCutoutNoCull(...)}
     * / {@code entityTranslucent(...)} 每次调用都会新建一个实例，而 RenderType 没有重写
     * equals/hashCode——直接每帧调用会让每个分组各开一个 ByteBufferBuilder（直接内存）
     * 并各产生一次 draw call。监守者出场模型 117 个分组共用 1 张纹理、拳模型 64 个分组
     * 共用 1 张，缓存后每帧各只剩 1 个批次，画面输出不变。
     */
    private static final Map<ResourceLocation, RenderType> CUTOUT_TYPES = new ConcurrentHashMap<>();
    private static final Map<ResourceLocation, RenderType> TRANSLUCENT_TYPES = new ConcurrentHashMap<>();

    /**
     * 渲染热路径复用（渲染线程独占）：每帧每根骨骼原本要新建 3 个 float[3] +
     * 1 个 Quaternionf + 每次采样 1 个 double[3]。递归时父骨骼在进入子骨骼前
     * 已用完这些值，子骨骼覆盖它们不影响结果。
     */
    private static final float[] BONE_POS = new float[3];
    private static final float[] BONE_ROT = new float[3];
    private static final float[] BONE_SCALE = new float[3];
    private static final double[] SAMPLE_SCRATCH = new double[3];
    private static final Quaternionf BONE_QUAT = new Quaternionf();
    /** 模型朝向（每次 renderModel 一次；rotationY 是「设置」而非累乘）。 */
    private static final Quaternionf YAW_QUAT = new Quaternionf();

    public NpcModelRenderer(BlockEntityRendererProvider.Context ctx) {}

    @Override
    public void render(NpcModelBlockEntity be, float tickDelta, PoseStack poseStack,
                       MultiBufferSource bufferSource, int light, int overlay) {
        BlockState state = be.getBlockState();
        if (!(state.getBlock() instanceof NpcModelBlock block)) return;
        NpcModelData.Model model = block.model();
        if (model.isEmpty() || model.length() <= 0f) return;

        Direction facing = state.getValue(NpcModelBlock.FACING);
        long gameTime = be.getLevel() != null ? be.getLevel().getGameTime() : 0L;
        float t = NpcModelData.animTime(model, gameTime, tickDelta);

        poseStack.pushPose();
        // 模型原点 = 方块中心底面上 → 平移到「方块中心 + 底面」
        poseStack.translate(0.5, 0.0, 0.5);
        // 朝向：模型 −z 面朝 FACING（正面朝放置者/观察者）
        poseStack.mulPose(YAW_QUAT.rotationY((float) Math.toRadians(180.0 - facing.toYRot())));
        renderBones(poseStack, bufferSource, model, t, light, overlay);
        poseStack.popPose();
    }

    /**
     * 通用模型出口（3.4.17）：调用方已把 PoseStack 放到模型脚底原点，
     * 内部按 {@code entityYaw} 转体（模型正面 −z 朝向实体前方：yaw 0 = +z）。
     * 不额外平移——方块 NPC 传 {@code facing.toYRot()}，监守者出场传服务端下发的 bodyYaw。
     */
    public static void renderModel(PoseStack poseStack, MultiBufferSource bufferSource,
                                   NpcModelData.Model model, float t, float entityYaw,
                                   int light, int overlay) {
        if (model == null || model.isEmpty()) return;
        poseStack.pushPose();
        poseStack.mulPose(YAW_QUAT.rotationY((float) Math.toRadians(180.0 - entityYaw)));
        renderBones(poseStack, bufferSource, model, t, light, overlay);
        poseStack.popPose();
    }

    private static void renderBones(PoseStack poseStack, MultiBufferSource bufferSource,
                                    NpcModelData.Model model, float t, int light, int overlay) {
        for (NpcModelData.Bone b : model.bones()) {
            if (b.parent() < 0) {
                renderBone(poseStack, bufferSource, model, b, t, light, overlay);
            }
        }
    }

    /** 骨骼递归：姿态矩阵 → 画本骨分组 → 子骨（DFS 序父先于子）。 */
    private static void renderBone(PoseStack poseStack, MultiBufferSource bufferSource,
                                   NpcModelData.Model model, NpcModelData.Bone bone,
                                   float t, int light, int overlay) {
        BONE_POS[0] = 0f;
        BONE_POS[1] = 0f;
        BONE_POS[2] = 0f;
        BONE_ROT[0] = 0f;
        BONE_ROT[1] = 0f;
        BONE_ROT[2] = 0f;
        BONE_SCALE[0] = 1f;
        BONE_SCALE[1] = 1f;
        BONE_SCALE[2] = 1f;
        NpcModelData.sampleTrack(model.track(bone.id(), NpcModelData.CHAN_POS), t, BONE_POS, SAMPLE_SCRATCH);
        NpcModelData.sampleTrack(model.track(bone.id(), NpcModelData.CHAN_ROT), t, BONE_ROT, SAMPLE_SCRATCH);
        NpcModelData.sampleTrack(model.track(bone.id(), NpcModelData.CHAN_SCALE), t, BONE_SCALE, SAMPLE_SCRATCH);
        // 3.4.17：Blockbench displayRotation 在动画角上逐轴相加静态组 rotation（# srot）
        BONE_ROT[0] += bone.staticRotX();
        BONE_ROT[1] += bone.staticRotY();
        BONE_ROT[2] += bone.staticRotZ();

        poseStack.pushPose();
        poseStack.translate(BONE_POS[0] * NpcModelData.POS_UNIT, BONE_POS[1] * NpcModelData.POS_UNIT,
            BONE_POS[2] * NpcModelData.POS_UNIT);
        poseStack.translate(bone.pivotX(), bone.pivotY(), bone.pivotZ());
        poseStack.mulPose(BONE_QUAT.rotationZYX(
            (float) Math.toRadians(BONE_ROT[2]), (float) Math.toRadians(BONE_ROT[1]),
            (float) Math.toRadians(BONE_ROT[0])));
        poseStack.scale(BONE_SCALE[0], BONE_SCALE[1], BONE_SCALE[2]);
        poseStack.translate(-bone.pivotX(), -bone.pivotY(), -bone.pivotZ());

        PoseStack.Pose entry = poseStack.last();
        for (NpcModelData.Group group : model.groupsOf(bone.id())) {
            VertexConsumer vc = bufferSource.getBuffer(renderType(group));
            int groupLight = group.fullbright() ? LightTexture.FULL_BRIGHT : light;
            for (NpcModelData.Poly p : group.quads()) {
                for (int i = 0; i < 4; i++) {
                    vc.addVertex(entry, p.pos[i * 3], p.pos[i * 3 + 1], p.pos[i * 3 + 2])
                        .setColor(group.r(), group.g(), group.b(), group.a())
                        .setUv(p.uv[i * 2], p.uv[i * 2 + 1])
                        .setOverlay(overlay)
                        .setLight(groupLight)
                        .setNormal(entry, p.nx, p.ny, p.nz);
                }
            }
        }

        // 子骨骼在父变换栈内递归（world = parent · local；烘焙 txt 保证 DFS 序父先于子、id=数组下标）
        NpcModelData.Bone[] bones = model.bones();
        for (int child : bone.children()) {
            if (child >= 0 && child < bones.length) {
                renderBone(poseStack, bufferSource, model, bones[child], t, light, overlay);
            }
        }
        poseStack.popPose();
    }

    /** 3.4.47：按（纹理, 半透明）缓存 RenderType——只减少批次数，不改变绘制内容与顺序。 */
    private static RenderType renderType(NpcModelData.Group group) {
        ResourceLocation texture = group.texture();
        return group.translucent()
            ? TRANSLUCENT_TYPES.computeIfAbsent(texture, RenderType::entityTranslucent)
            : CUTOUT_TYPES.computeIfAbsent(texture, RenderType::entityCutoutNoCull);
    }

    // 通道求值已下沉 NpcModelData.sampleTrack（渲染 / 客户端补命中 / 预览器同一规则）。

    @Override
    public boolean shouldRenderOffScreen(NpcModelBlockEntity be) {
        return true;   // 模型 2 格高、细长：方块中心出屏时仍渲染（避免近处突然消失）
    }

    @Override
    public int getViewDistance() {
        return 48;     // 865 面/体，比展示柜（64）收敛一档；上线前 ≥5 NPC 同屏帧测复核
    }
}
