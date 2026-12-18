package com.cowboymod.warden.client;

import com.cowboymod.client.CowboyClientEvents;
import com.cowboymod.CowboyMod;
import com.cowboymod.warden.WardenConstants;
import com.cowboymod.warden.WardenSonicBombService;
import com.cowboymod.warden.item.SonicBombItem;
import com.cowboymod.warden.item.WardenArmItem;
import com.cowboymod.warden.network.WardenAnimPayload;
import com.cowboymod.warden.network.WardenSoundPayload;
import com.cowboymod.warden.network.WardenVeilPayload;
import com.cowboymod.warden.particle.WardenParticles;
import net.fabricmc.fabric.api.client.particle.v1.ParticleFactoryRegistry;
import io.wifi.starrailexpress.event.client.CommonInstinctEvents;
import io.wifi.starrailexpress.util.TrueFalseAndCustomResult;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.LivingEntityFeatureRendererRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.world.entity.EntityType;
import org.agmas.noellesroles.client.event.RoleHudRenderCallback;

/**
 * 监守者客户端注册：payload 接收 / HUD / 直觉 / 手臂渲染层。
 * 在 CowboyModClient.onInitializeClient() 里调用一次。
 */
public final class WardenClientInit {
    private WardenClientInit() {}

    public static void register() {
        // 手臂客户端行为：原版刀同款 4 格射线 + C2S 包（服务端在 WardenArmAttackHandler 结算）
        WardenArmItem.clientUse = WardenArmClient::onUse;

        ClientPlayNetworking.registerGlobalReceiver(WardenSoundPayload.TYPE, (payload, context) ->
                CowboyClientEvents.execute(context.client(), () -> WardenClient.onPayload(payload)));

        // 深暗之域全黑（3.4.46）：不再看头盔栏物品，纯客户端状态
        ClientPlayNetworking.registerGlobalReceiver(WardenVeilPayload.TYPE, (payload, context) ->
                CowboyClientEvents.execute(context.client(), () -> WardenClient.setVeilActive(payload.active())));

        // 出场/攻击动画（3.3.4）：只记录本地开始时刻，不改变实体 metadata
        ClientPlayNetworking.registerGlobalReceiver(WardenAnimPayload.TYPE, (payload, context) ->
                CowboyClientEvents.execute(context.client(), () -> WardenAnimClient.onPayload(payload)));

        ClientTickEvents.END_CLIENT_TICK.register(client -> WardenClient.tick());
        ClientTickEvents.END_CLIENT_TICK.register(client -> WardenAnimClient.tick());
        // 手臂特殊形态（3.4.29）：悬浮拳的「拿出/收回」状态机
        ClientTickEvents.END_CLIENT_TICK.register(client -> WardenFistClient.tick());

        RoleHudRenderCallback.EVENT.register(WardenConstants.ROLE_ID, WardenClientHud::render);

        // 幽匿声爆：SRE 原生蓄力条上方只显示距离数值（无单位、无秒数文字）。
        HudRenderCallback.EVENT.register((graphics, delta) -> {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || !mc.player.isUsingItem()) return;
            if (!(mc.player.getUseItem().getItem() instanceof SonicBombItem)) return;
            int distance = (int) Math.round(WardenSonicBombService.chargeDistance(mc.player.getTicksUsingItem()));
            String text = Integer.toString(distance);
            int x = graphics.guiWidth() / 2 - mc.font.width(text) / 2;
            int y = graphics.guiHeight() - 35 - 12;
            graphics.drawString(mc.font, text, x, y, 0xFFFFFFFF, true);
        });

        // 3.4.37：商店购买冷却的悬停剩余秒数（图标上的冷却罩见 WardenShopOverlay）
        WardenShopTooltips.register();

        // 3.4.45：幽匿声爆的音波圆圈（复用原版 sonic_boom 贴图，只把缩放做成参数）
        ParticleFactoryRegistry.getInstance().register(WardenParticles.SONIC_RING,
                SonicRingParticle.Provider::new);

        CommonInstinctEvents.ALIVE_COMMON_BEFORE_EVENT.register((player, entity, original) -> {
            if (!WardenClient.isWardenView()) return TrueFalseAndCustomResult.pass();
            if (entity instanceof AbstractClientPlayer target) {
                if (WardenClient.isHiddenPlayer(target)) return TrueFalseAndCustomResult.disallow();
                return TrueFalseAndCustomResult.pass();
            }
            if (WardenClient.isOwnShrieker(entity)) return TrueFalseAndCustomResult.allow();
            return TrueFalseAndCustomResult.pass();
        });

        LivingEntityFeatureRendererRegistrationCallback.EVENT.register(
                (entityType, entityRenderer, registrationHelper, context) -> {
                    if (entityType == EntityType.PLAYER && entityRenderer instanceof PlayerRenderer playerRenderer) {
                        registrationHelper.register(new WardenArmLayer(playerRenderer));
                    }
                });

        // 3.4.47：烘焙模型后台预载。主线程第一次渲染时才解析会卡帧——出场模型 3.8MB /
        // 69,722 个关键帧（实测 50~130ms，低配机更久），三份拳模型合计约 2.1MB。
        // 在客户端初始化时丢给后台线程解析（NpcModelData 的缓存是 ConcurrentHashMap），
        // 首次共鸣 / 首次拿出悬浮拳就不再走前台解析。
        Thread preloadThread = new Thread(() -> {
            try {
                WardenAnimRenderer.preload();
                WardenFistClient.preload();
            } catch (Throwable t) {
                CowboyMod.LOGGER.warn("[warden] 模型后台预载失败（首次使用时前台重试）", t);
            }
        }, "warden-model-preload");
        preloadThread.setDaemon(true);
        preloadThread.start();
    }
}
