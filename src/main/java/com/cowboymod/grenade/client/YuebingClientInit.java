package com.cowboymod.grenade.client;

import com.cowboymod.client.CowboyClientEvents;
import com.cowboymod.CowboyMod;
import com.cowboymod.grenade.network.YuebingBoomS2C;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;

/**
 * 玥饼手雷客户端注册：爆炸包接收 + 两套状态机的 tick + 世界空间渲染。
 * 在 {@code CowboyModClient.onInitializeClient()} 里调用一次。
 *
 * <p>模型预载放在独立守护线程（{@code NpcModelData} 的缓存是 ConcurrentHashMap），
 * 与监守者 3.4.47 同一取向：5 个 txt 合计约 1.5MB，首次拿出/投掷不走前台解析。
 */
public final class YuebingClientInit {

    private YuebingClientInit() {}

    public static void register() {
        ClientPlayNetworking.registerGlobalReceiver(YuebingBoomS2C.TYPE, (payload, context) ->
                CowboyClientEvents.execute(context.client(), () -> YuebingBoomRenderer.onPayload(payload)));

        ClientTickEvents.END_CLIENT_TICK.register(client -> YuebingAnimClient.tick());
        ClientTickEvents.END_CLIENT_TICK.register(client -> YuebingBoomRenderer.tick());

        // AFTER_ENTITIES：此时 PoseStack 已在相机空间，方块实体/粒子都已画完，
        // 爆炸演出盖在实体之上、名字牌之下（与原版爆炸粒子的层次一致）
        WorldRenderEvents.AFTER_ENTITIES.register(YuebingBoomRenderer::render);

        Thread preloadThread = new Thread(() -> {
            try {
                YuebingAnimClient.preload();
            } catch (Throwable t) {
                CowboyMod.LOGGER.warn("[yuebing] 模型后台预载失败（首次使用时前台重试）", t);
            }
        }, "yuebing-model-preload");
        preloadThread.setDaemon(true);
        preloadThread.start();
    }
}
