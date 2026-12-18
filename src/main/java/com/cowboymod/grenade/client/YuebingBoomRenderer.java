package com.cowboymod.grenade.client;

import com.cowboymod.grenade.network.YuebingBoomS2C;
import com.kghua.npcai.client.renderer.NpcModelRenderer;
import com.kghua.npcai.data.NpcModelData;
import com.mojang.blaze3d.vertex.PoseStack;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * 玥饼手雷爆炸特效（3.4.54）：替代原版的三次爆炸粒子包。
 *
 * <p>原版 {@code GrenadeEntity.method_7488} 里的 {@code BIG_EXPLOSION} / 烟雾 / 物品碎片
 * 三个 {@code method_14199} 已被 habitrain 的 {@code GrenadeImpactEffectMixin} 对该皮肤
 * 全部返回 0；音效 {@code ITEM_GRENADE_EXPLODE}、伤害、击杀与商店结算全部保持原版。
 *
 * <p>动画来自烘焙模型 {@code yuebing_grenade_boom.txt}（1.875s 一次性；8 块饼屑 +
 * 兔子 + 奶娃径向飞散后 scale→0），几何已整体归零到爆点。时长/骨数一律读模型，
 * 换 bbmodel 重烘即生效。用 {@code WorldRenderEvents.AFTER_ENTITIES}
 * 在世界空间画：该事件里 PoseStack 是相机相对坐标，所以平移 {@code 爆点 − 相机位置}。
 *
 * <p>灯光固定 {@code FULL_BRIGHT}：爆炸在半黑车厢里也该是亮的，且这道演出不应被
 * 环境亮度吃掉（与监守者出场模型同一取向）。
 */
public final class YuebingBoomRenderer {

    /** 同时存在的爆炸上限（防止极端情况下堆积）。 */
    private static final int MAX_ACTIVE = 16;

    private record Boom(Vec3 pos, long startTick) {}

    private static final List<Boom> ACTIVE = new ArrayList<>();
    private static ClientLevel lastLevel;

    private YuebingBoomRenderer() {}

    /** 收到服务端广播（已在客户端主线程）。 */
    public static void onPayload(YuebingBoomS2C payload) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        if (ACTIVE.size() >= MAX_ACTIVE) ACTIVE.remove(0);
        ACTIVE.add(new Boom(new Vec3(payload.x(), payload.y(), payload.z()), mc.level.getGameTime()));
    }

    /** 每客户端 tick：切维度清空，播完的移除。 */
    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != lastLevel) {
            clear();
            lastLevel = mc.level;
        }
        if (mc.level == null || ACTIVE.isEmpty()) return;
        long now = mc.level.getGameTime();
        double length = NpcModelData.get(YuebingAnimClient.BOOM).length();
        ACTIVE.removeIf(boom -> (now - boom.startTick()) / 20.0D >= length);
    }

    /** {@code WorldRenderEvents.AFTER_ENTITIES}。 */
    public static void render(WorldRenderContext context) {
        if (ACTIVE.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        NpcModelData.Model model = NpcModelData.get(YuebingAnimClient.BOOM);
        if (model.isEmpty() || model.length() <= 0.0) return;

        PoseStack poseStack = context.matrixStack();
        MultiBufferSource buffers = context.consumers();
        if (poseStack == null || buffers == null) return;

        float partialTick = context.tickCounter().getGameTimeDeltaPartialTick(false);
        long now = mc.level.getGameTime();
        Vec3 camera = context.camera().getPosition();
        float length = (float) model.length();

        for (Boom boom : ACTIVE) {
            float t = (now - boom.startTick() + partialTick) / 20.0F;
            if (t < 0F || t > length) continue;
            Vec3 pos = boom.pos();
            poseStack.pushPose();
            poseStack.translate(pos.x - camera.x, pos.y - camera.y, pos.z - camera.z);
            NpcModelRenderer.renderModel(poseStack, buffers, model, t, 0F,
                    LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY);
            poseStack.popPose();
        }
    }

    public static void clear() {
        ACTIVE.clear();
        lastLevel = null;
    }
}
