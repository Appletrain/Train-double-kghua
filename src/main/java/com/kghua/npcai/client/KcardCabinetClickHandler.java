package com.kghua.npcai.client;

import com.kghua.npcai.block.KcardDisplayCabinetBlock;
import com.kghua.npcai.data.KcardCabinetData;
import com.cowboymod.kcard.network.KcardActionC2S;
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

import java.util.Optional;

/**
 * K卡展示柜「点模型任意处都能开面板」的客户端补命中（M5.5，仿 WebsiteBlockClickHandler）。
 *
 * 为什么需要：展示柜是 1×1 方块，命中盒保持默认 1×1×1（碰撞/选中轮廓正常），而模型高约 1.66 格
 * （顶部伸出格子 0.66），伸出去的部分原版射线打不到方块、右键没反应。这里补一层精确命中：
 *
 * - 只在「右键按下的一瞬间」判定（自己判边沿，不 consumeClick）；
 * - 准星 <b>MISS</b> → 直接用眼睛射线（长度=方块交互距离）与烘焙四边形求交，命中即发
 *   C2S open（服务端 KcardSummonService.openPanel，与 /kcard 同链）；
 * - 准星命中<b>别的方块/实体</b> → 只有柜子求交距离更近才接管（不抢箱子/按钮等的右键交互）；
 * - 准星命中<b>柜子本体</b>（1×1 命中盒内）→ 直接让路，走原版 useWithoutItem 路径；
 * - 双面命中（站在模型里侧也能点到），取最近的柜子。
 *
 * 与渲染器同一套朝向：世界 = 方块位置 + (0.5, 0, 0.5) + Ry(−toYRot)·局部坐标（柜子正面 +z）。
 * 全部逻辑包在 try/catch 里：客户端钩子绝不允许影响游戏。
 */
public final class KcardCabinetClickHandler {

    private static boolean lastUseDown = false;

    private KcardCabinetClickHandler() {}

    public static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(KcardCabinetClickHandler::tick);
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

            // 原版已命中的东西（方块或实体）当作「挡路者」：柜子求交必须比它更近才接管。
            double blockingDist = Double.MAX_VALUE;
            if (client.hitResult != null && client.hitResult.getType() == HitResult.Type.BLOCK) {
                BlockHitResult bhr = (BlockHitResult) client.hitResult;
                BlockState st = client.level.getBlockState(bhr.getBlockPos());
                if (st.getBlock() instanceof KcardDisplayCabinetBlock) {
                    return; // 柜子本体命中 → 原版 useWithoutItem 路径（服务端 openPanel）
                }
                blockingDist = eye.distanceTo(bhr.getLocation());
            }
            if (client.crosshairPickEntity != null) {
                AABB bb = client.crosshairPickEntity.getBoundingBox();
                Optional<Vec3> hit = bb.clip(eye, end);
                double d = hit.map(eye::distanceTo).orElse(bb.getCenter().distanceTo(eye));
                if (d < blockingDist) blockingDist = d;
            }

            KcardCabinetData.Model model = KcardCabinetData.get();
            if (model.isEmpty()) return;

            int r = (int) Math.ceil(reach) + 2;
            BlockPos origin = client.player.blockPosition();
            double best = Double.MAX_VALUE;
            BlockPos bestPos = null;
            for (BlockPos pos : BlockPos.betweenClosed(origin.offset(-r, -r, -r), origin.offset(r, r, r))) {
                BlockState state = client.level.getBlockState(pos);
                if (!(state.getBlock() instanceof KcardDisplayCabinetBlock)) continue;
                double t = intersect(eye, end, pos, state.getValue(KcardDisplayCabinetBlock.FACING), model);
                if (t >= 0 && t * reach < best) {
                    best = t * reach;
                    bestPos = pos.immutable();
                }
            }
            if (bestPos != null && best < blockingDist - 1e-4) {
                // 10-06：携带柜子位置——界面据此显示「展示柜」页签（服务端校验方块与距离）
                ClientPlayNetworking.send(new KcardActionC2S(KcardActionC2S.OPEN, "", bestPos.asLong()));
            }
        } catch (Throwable ignored) {
            // 客户端交互钩子：任何异常都不影响游戏
        }
    }

    /** 射线与某个展示柜模型的最近交点（返回 0~1 的射线参数；无交点 -1） */
    private static double intersect(Vec3 from, Vec3 to, BlockPos pos, Direction facing, KcardCabinetData.Model model) {
        // 渲染朝向 θ = −toYRot（柜子正面 +z）
        double theta = Math.toRadians(-facing.toYRot());
        double c = Math.cos(theta);
        double s = Math.sin(theta);
        Vec3 a = toLocal(from, pos, c, s);
        Vec3 b = toLocal(to, pos, c, s);
        if (!clipBox(a, b, model.bounds())) return -1.0;
        Vec3 dir = b.subtract(a);
        double best = -1.0;
        for (KcardCabinetData.Group g : model.groups()) {
            for (KcardCabinetData.Poly p : g.quads()) {
                double t1 = tri(a, dir, p.pos, 0, 1, 2);
                if (t1 >= 0 && (best < 0 || t1 < best)) best = t1;
                double t2 = tri(a, dir, p.pos, 0, 2, 3);
                if (t2 >= 0 && (best < 0 || t2 < best)) best = t2;
            }
        }
        return best;
    }

    /** 世界坐标 → 模型局部坐标（渲染变换的逆：先减方块中心，再绕 y 轴转 -θ） */
    private static Vec3 toLocal(Vec3 w, BlockPos pos, double c, double s) {
        double x = w.x - pos.getX() - 0.5;
        double y = w.y - pos.getY();       // 模型局部 y=0 在方块底面
        double z = w.z - pos.getZ() - 0.5;
        // JOML rotateY(θ)：x' = c·x + s·z, z' = -s·x + c·z → 逆变换用 -θ
        return new Vec3(c * x - s * z, y, s * x + c * z);
    }

    /** 局部包围盒 slab 测试（起点在盒内也算可能命中，取 [0,1] 线段范围） */
    private static boolean clipBox(Vec3 a, Vec3 b, float[] bb) {
        double[] o = {a.x, a.y, a.z};
        double[] d = {b.x - a.x, b.y - a.y, b.z - a.z};
        double[] lo = {bb[0], bb[1], bb[2]};
        double[] hi = {bb[3], bb[4], bb[5]};
        double t0 = 0.0;
        double t1 = 1.0;
        for (int i = 0; i < 3; i++) {
            if (Math.abs(d[i]) < 1e-9) {
                if (o[i] < lo[i] - 1e-6 || o[i] > hi[i] + 1e-6) return false;
            } else {
                double ta = (lo[i] - o[i]) / d[i];
                double tb = (hi[i] - o[i]) / d[i];
                if (ta > tb) {
                    double tmp = ta;
                    ta = tb;
                    tb = tmp;
                }
                if (ta > t0) t0 = ta;
                if (tb < t1) t1 = tb;
                if (t0 > t1) return false;
            }
        }
        return true;
    }

    /** Möller–Trumbore（双面）：返回 0~1 的射线参数，未命中 -1 */
    private static double tri(Vec3 o, Vec3 d, float[] v, int i0, int i1, int i2) {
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
