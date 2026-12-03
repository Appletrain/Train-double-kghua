package com.kghua.npcai.client;

import com.kghua.npcai.block.NpcModelBlock;
import com.kghua.npcai.data.NpcModelData;
import com.kghua.npcai.network.NpcInteractC2S;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.Optional;

/**
 * 模型 NPC「点模型任意处都能开面板」的客户端补命中（S3，仿 KcardCabinetClickHandler）。
 *
 * 为什么需要：模型 NPC 的选中盒只有核心体积 {@code (3,0,3,13,30,13)}（0.63×0.63、高 1.875），
 * 而动画（玩手机摸鱼）会把四肢/手机伸出盒外——那部分原版射线打不到方块、右键没反应。
 * 这里补一层精确命中：用与渲染器<b>同一套动画求值</b>（{@link NpcModelData#sampleTrack} +
 * 每骨矩阵 = T(pos×POS_UNIT)·T(pivot)·R·S·T(−pivot) 沿父链累积，R=Rz·Ry·Rx＝
 * {@code Quaternionf().rotationZYX(z,y,x)}——Blockbench free 格式 {@code Format.euler_order} 默认
 * 'ZYX'，2026-10-06 手机姿态修复），
 * 把视线射线变换进每根骨骼的局部空间与烘焙四边形做 Möller–Trumbore 求交。
 *
 * - 只在「右键按下的一瞬间」判定（自己判边沿，不 consumeClick）；
 * - 准星 <b>MISS</b> → 直接用眼睛射线（长度=方块交互距离）求交，命中即发 C2S（服务端
 *   NpcPanelService.dispatch 与基部命中同一入口）；
 * - 准星命中<b>别的方块/实体</b> → 只有模型求交距离更近才接管；
 * - 准星命中<b>模型 NPC 方块本体</b>（选中盒内）→ 让路走原版 useWithoutItem 路径；
 * - 时间与渲染器同一公式：t = {@link NpcModelData#animTime}(gameTime, 1)——tickDelta=1 估计
 *   「下一 tick 的画面姿态」（渲染器用 partialTick）；相位同 PHASE_SECONDS=0，判定与画面姿态一致。
 *
 * 与渲染器同一朝向：world = 方块位置 + (0.5,0,0.5) + Ry(180°−toYRot)·模型局部（模型正面 −z）。
 * 全部逻辑包在 try/catch 里：客户端钩子绝不允许影响游戏。
 */
public final class NpcModelClickHandler {

    private static boolean lastUseDown = false;

    private NpcModelClickHandler() {}

    public static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(NpcModelClickHandler::tick);
    }

    private static void tick(Minecraft client) {
        boolean down = client.options.keyUse.isDown();
        boolean edge = down && !lastUseDown; // 自己判边沿：不 consumeClick，避免影响原版按键处理
        lastUseDown = down;
        if (!edge) return;
        try {
            if (client.screen != null || client.player == null || client.level == null) return;

            Vec3 eye = client.player.getEyePosition();
            double reach = client.player.blockInteractionRange();
            Vec3 end = eye.add(client.player.getViewVector(1.0f).scale(reach));

            // 原版已命中的东西（方块或实体）当作「挡路者」：模型求交必须比它更近才接管。
            double blockingDist = Double.MAX_VALUE;
            if (client.hitResult != null && client.hitResult.getType() == HitResult.Type.BLOCK) {
                BlockHitResult bhr = (BlockHitResult) client.hitResult;
                BlockState st = client.level.getBlockState(bhr.getBlockPos());
                if (st.getBlock() instanceof NpcModelBlock) {
                    return; // 方块本体命中 → 原版 useWithoutItem 路径（服务端 dispatch）
                }
                blockingDist = eye.distanceTo(bhr.getLocation());
            }
            if (client.crosshairPickEntity != null) {
                AABB bb = client.crosshairPickEntity.getBoundingBox();
                Optional<Vec3> hit = bb.clip(eye, end);
                double d = hit.map(eye::distanceTo).orElse(bb.getCenter().distanceTo(eye));
                if (d < blockingDist) blockingDist = d;
            }

            int r = (int) Math.ceil(reach) + 2;
            BlockPos origin = client.player.blockPosition();
            double best = Double.MAX_VALUE;
            BlockPos bestPos = null;
            for (BlockPos pos : BlockPos.betweenClosed(origin.offset(-r, -r, -r), origin.offset(r, r, r))) {
                BlockState state = client.level.getBlockState(pos);
                if (!(state.getBlock() instanceof NpcModelBlock block)) continue;
                NpcModelData.Model model = block.model();
                if (model.isEmpty() || model.length() <= 0f) continue;
                double t = intersect(client, model, eye, end, pos, state.getValue(NpcModelBlock.FACING));
                if (t >= 0 && t * reach < best) {
                    best = t * reach;
                    bestPos = pos.immutable();
                }
            }
            if (bestPos != null && best < blockingDist - 1e-4) {
                // base 命中走原版链；伸出部分点中 → 补命中发 C2S（服务端按方块/距离/权限权威校验）
                ClientPlayNetworking.send(new NpcInteractC2S(bestPos.asLong()));
            }
        } catch (Throwable ignored) {
            // 客户端交互钩子：任何异常都不影响游戏
        }
    }

    /** 射线与某个模型 NPC（当前动画姿态）的最近交点（返回 0~1 的射线参数；无交点 -1）。 */
    private static double intersect(Minecraft client, NpcModelData.Model model,
                                    Vec3 from, Vec3 to, BlockPos pos, Direction facing) {
        // 渲染变换的逆：world → 模型局部（先减方块中心，再绕 y 轴转 β = toYRot − 180°
        // 即 Ry(180°−toYRot) 的逆；与渲染器 mulPose(rotateY(180°−toYRot)) 同源）
        double beta = Math.toRadians(facing.toYRot() - 180.0);
        double cb = Math.cos(beta);
        double sb = Math.sin(beta);
        Vec3 a = toModel(from, pos, cb, sb);
        Vec3 b = toModel(to, pos, cb, sb);

        // 动画时间与渲染器同一公式（tickDelta=1 估计下一 tick）；相位同 PHASE_SECONDS=0 → 判定与画面姿态一致
        long gameTime = client.level != null ? client.level.getGameTime() : 0L;
        float t = NpcModelData.animTime(model, gameTime, 1.0f);

        Matrix4f[] mats = boneMatrices(model, t);
        NpcModelData.Bone[] bones = model.bones();
        double best = -1.0;
        for (int i = 0; i < bones.length; i++) {
            NpcModelData.Group[] groups = model.groupsOf(i);
            if (groups.length == 0) continue;
            // 射线变换进骨骼局部空间（仿射变换保参数 t）→ 与烘焙四边形求交
            // transformProject = 矩阵乘 + w 透视除法；骨骼矩阵全仿射（w'≡1）故等价于位置变换
            //（joml 1.10.5 的 Matrix4f 无 Vector3f transform/mul 重载，只有 transformProject）
            Matrix4f inv = new Matrix4f(mats[i]).invert();
            Vector3f la = new Vector3f((float) a.x, (float) a.y, (float) a.z);
            inv.transformProject(la);
            Vector3f lb = new Vector3f((float) b.x, (float) b.y, (float) b.z);
            inv.transformProject(lb);
            Vector3f dir = new Vector3f(lb).sub(la);
            for (NpcModelData.Group g : groups) {
                for (NpcModelData.Poly p : g.quads()) {
                    double t1 = tri(la, dir, p.pos, 0, 1, 2);
                    if (t1 >= 0 && (best < 0 || t1 < best)) best = t1;
                    double t2 = tri(la, dir, p.pos, 0, 2, 3);
                    if (t2 >= 0 && (best < 0 || t2 < best)) best = t2;
                }
            }
        }
        return best;
    }

    /** 每根骨骼的「模型空间→局部」矩阵（DFS 序父先于子；与渲染器 PoseStack 栈同一乘法顺序）。 */
    private static Matrix4f[] boneMatrices(NpcModelData.Model model, float t) {
        NpcModelData.Bone[] bones = model.bones();
        Matrix4f[] mats = new Matrix4f[bones.length];
        float[] p = new float[3];
        float[] r = new float[3];
        float[] s = new float[3];
        for (int i = 0; i < bones.length; i++) {
            NpcModelData.Bone bone = bones[i];
            p[0] = p[1] = p[2] = 0f;
            r[0] = r[1] = r[2] = 0f;
            s[0] = s[1] = s[2] = 1f;
            NpcModelData.sampleTrack(model.track(bone.id(), NpcModelData.CHAN_POS), t, p);
            NpcModelData.sampleTrack(model.track(bone.id(), NpcModelData.CHAN_ROT), t, r);
            NpcModelData.sampleTrack(model.track(bone.id(), NpcModelData.CHAN_SCALE), t, s);
            Matrix4f m = bone.parent() >= 0 && bone.parent() < mats.length && mats[bone.parent()] != null
                ? new Matrix4f(mats[bone.parent()])
                : new Matrix4f();
            m.translate(p[0] * NpcModelData.POS_UNIT, p[1] * NpcModelData.POS_UNIT, p[2] * NpcModelData.POS_UNIT);
            m.translate(bone.pivotX(), bone.pivotY(), bone.pivotZ());
            m.rotate(new Quaternionf().rotationZYX(
                (float) Math.toRadians(r[2]), (float) Math.toRadians(r[1]), (float) Math.toRadians(r[0])));
            m.scale(s[0], s[1], s[2]);
            m.translate(-bone.pivotX(), -bone.pivotY(), -bone.pivotZ());
            mats[i] = m;
        }
        return mats;
    }

    /** 世界坐标 → 模型局部坐标（方块中心为原点、底面 y=0；Ry(β) 逆变换）。 */
    private static Vec3 toModel(Vec3 w, BlockPos pos, double cb, double sb) {
        double x = w.x - pos.getX() - 0.5;
        double y = w.y - pos.getY();
        double z = w.z - pos.getZ() - 0.5;
        // JOML rotateY(β)：x' = c·x + s·z, z' = −s·x + c·z
        return new Vec3(cb * x + sb * z, y, -sb * x + cb * z);
    }

    /** Möller–Trumbore（双面）：返回 0~1 的射线参数，未命中 -1。 */
    private static double tri(Vector3f o, Vector3f d, float[] v, int i0, int i1, int i2) {
        double ax = v[i0 * 3], ay = v[i0 * 3 + 1], az = v[i0 * 3 + 2];
        double e1x = v[i1 * 3] - ax, e1y = v[i1 * 3 + 1] - ay, e1z = v[i1 * 3 + 2] - az;
        double e2x = v[i2 * 3] - ax, e2y = v[i2 * 3 + 1] - ay, e2z = v[i2 * 3 + 2] - az;
        double px = d.y * e2z - d.z * e2y;
        double py = d.z * e2x - d.x * e2z;
        double pz = d.x * e2y - d.y * e2x;
        double det = e1x * px + e1y * py + e1z * pz;
        if (Math.abs(det) < 1e-12) return -1.0;
        double inv = 1.0 / det;
        double tx = o.x - ax, ty = o.y - ay, tz = o.z - az;
        double u = (tx * px + ty * py + tz * pz) * inv;
        if (u < -1e-6 || u > 1.0 + 1e-6) return -1.0;
        double qx = ty * e1z - tz * e1y;
        double qy = tz * e1x - tx * e1z;
        double qz = tx * e1y - ty * e1x;
        double w = (d.x * qx + d.y * qy + d.z * qz) * inv;
        if (w < -1e-6 || u + w > 1.0 + 1e-6) return -1.0;
        double t = (e2x * qx + e2y * qy + e2z * qz) * inv;
        return (t >= 0.0 && t <= 1.0) ? t : -1.0;
    }
}
