package com.cowboymod.client;

import com.cowboymod.CowboyMod;
import com.cowboymod.entity.CowboyPuppetEntity;
import com.cowboymod.modifier.StorageGuard;
import com.cowboymod.network.CowboyDuelSyncS2C;
import io.wifi.starrailexpress.api.CoinDisplayApi;
import io.wifi.starrailexpress.index.TMMItems;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.fabricmc.fabric.api.resource.ResourcePackActivationType;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.item.ItemProperties;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

public class CowboyModClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        CowboyMod.LOGGER.info("Western Cowboy client initializing...");
        CoinDisplayApi.registerMask(StorageGuard::isStored);
        ClientPlayNetworking.registerGlobalReceiver(CowboyDuelSyncS2C.TYPE, (payload, context) ->
                CowboyClientEvents.execute(context.client(), () -> CowboyDuelClientState.apply(payload)));
        ClientTickEvents.END_CLIENT_TICK.register(mc -> CowboyDuelClientState.tickClient());
        CowboyDuelHud.register();
        SkinIconExporter.init();
        // K卡闪卡渲染（核心着色器注册 + 客户端开关；动态不可用时自动走静态贴图）
        com.cowboymod.kcard.client.KcardClient.init();
        // 监守者（3.3.0）：payload 接收 / HUD / 直觉 / 手臂渲染层 / 视野 mixin 状态
        com.cowboymod.warden.client.WardenClientInit.register();
        // 3.4.17：后台预载监守者娘出场模型（1.6MB txt / ~25k 轨道键），避免首次共鸣卡一帧
        java.util.concurrent.CompletableFuture.runAsync(
                com.cowboymod.warden.client.WardenAnimRenderer::preload);
        // 3.4.29：手臂特殊形态的三条动画（起始/循环/上勾拳，共约 1MB txt）
        java.util.concurrent.CompletableFuture.runAsync(
                com.cowboymod.warden.client.WardenFistClient::preload);
        // 3.4.54：玥饼手雷（爆炸包接收 / 两套状态机 tick / 世界渲染 / 后台预载 5 个模型）
        com.cowboymod.grenade.client.YuebingClientInit.register();
        // 3.4.72：一一刃 / 一一圣刃接进「自定义手持」渲染链（皮肤判定 / 时段 / 逐帧贴图）
        com.cowboymod.knife.client.ViewmodelRegistry.register(
                com.cowboymod.knife.client.YiyiBladeClient.INSTANCE);
        com.cowboymod.knife.client.ViewmodelRegistry.register(
                com.cowboymod.knife.client.YiyiHolyBladeClient.INSTANCE);
        // 一一刃 6 段 / 一一圣刃 3 段，共约 1.5MB txt，同样后台预载
        com.cowboymod.knife.client.YiyiBladeClient.register();
        java.util.concurrent.CompletableFuture.runAsync(
                com.cowboymod.knife.client.YiyiBladeClient::preload);
        com.cowboymod.knife.client.YiyiHolyBladeClient.register();
        java.util.concurrent.CompletableFuture.runAsync(
                com.cowboymod.knife.client.YiyiHolyBladeClient::preload);
        // 3.4.88：一一刃「动作开/关」服务端快照接收（第三人称是否外放作者动作）
        com.cowboymod.knife.client.YiyiBladeActionClient.register();
        if (FabricLoader.getInstance().isModLoaded("habitrain_lottery")) {
            try {
                com.cowboymod.knife.client.YiyiBladeWardrobe.register();
            } catch (LinkageError missingWardrobeApi) {
                CowboyMod.LOGGER.warn("Lottery lacks wardrobe actions, skipping the Yiyi action button", missingWardrobeApi);
            }
        }
        // 3.4.80：kg 左轮（3 段动画 + 常态手持 + 枪口烟雾/火光；音效开关 = 皮肤柜里的声音按钮，
        // 另外留了 /cowboy gunsound 方便命令党，两条路写的是同一份上游数据，不占按键）
        com.cowboymod.knife.client.ViewmodelRegistry.register(
                com.cowboymod.knife.client.KgRevolverClient.INSTANCE);
        com.cowboymod.knife.client.KgRevolverClient.register();
        java.util.concurrent.CompletableFuture.runAsync(
                com.cowboymod.knife.client.KgRevolverClient::preload);
        // 3.5.3：元旦限定左轮三套（赤焰跨年 / 瑞雪红灯 / 零点星河）—— 与 K左轮G 同一套状态机/渲染/音效
        for (com.cowboymod.knife.client.NewYearRevolverClient client
                : com.cowboymod.knife.client.NewYearRevolverClient.ALL) {
            com.cowboymod.knife.client.ViewmodelRegistry.register(client);
        }
        com.cowboymod.knife.client.NewYearRevolverClient.register();
        java.util.concurrent.CompletableFuture.runAsync(
                com.cowboymod.knife.client.NewYearRevolverClient::preload);
        // 3.4.90：玥饼手雷的第一人称也走作者模型（手持 / 蓄力开始 / 蓄力持续 / 扔出四段原样，
        // 整具模型恒定平移到画面右下；扔出当帧手上已空，靠 ownsLocal 的粘滞窗口补完 0.5s）
        com.cowboymod.knife.client.ViewmodelRegistry.register(
                com.cowboymod.grenade.client.YuebingViewmodel.INSTANCE);
        // 3.4.85：K护手剑（球棒皮，4 段「播完停末帧」状态机：拿出 → 挥动1 → 2 → 3 → 1…）
        com.cowboymod.knife.client.ViewmodelRegistry.register(
                com.cowboymod.knife.client.KgSwordClient.INSTANCE);
        com.cowboymod.knife.client.KgSwordClient.register();
        java.util.concurrent.CompletableFuture.runAsync(
                com.cowboymod.knife.client.KgSwordClient::preload);
        EntityRendererRegistry.register(CowboyMod.COWBOY_PUPPET, ctx ->
                new EntityRenderer<CowboyPuppetEntity>(ctx) {
                    @Override public ResourceLocation getTextureLocation(CowboyPuppetEntity e) { return null; }
                    @Override public void render(CowboyPuppetEntity e, float yaw, float tickDelta,
                                                   PoseStack ms, MultiBufferSource vcp, int light) {}
                });

        registerLockpickPack();
        registerLockpickSkin();

        CowboyMod.LOGGER.info("Western Cowboy client ready!");

        // Initialize Vengeance Agent client (HuaRoleMods addon)
        new xiao.hua.HuarolemodsClient().onInitializeClient();
        CowboyClientEvents.register();
    }

    /**
     * 开锁器材质（用户 2026-10-20，3.4.26 监守者专属；3.4.27 改为物品栈标记）。
     *
     * <p>不能新建物品——SRE 的门锁判定是 {@code stack.is(TMMItems.LOCKPICK)}，
     * 自定义物品开不了门，所以只能给原版开锁器模型加 overrides。
     *
     * <p>3.4.26 以前是内置资源包直接覆盖 {@code assets/wathe/textures/item/lockpick.png}
     * （外加主 assets 的兜底副本），结果**所有玩家**的开锁器都变成 sculk。
     * 3.4.26 改成「按本地观察者判定」后，只有监守者自己看得到皮肤。
     * 3.4.27 起资源包只覆盖 {@code assets/trainmurdermystery/models/item/lockpick.json}
     * （物品真实模型，parent 是 {@code wathe:item/lockpick}；只加 overrides），
     * 谓词读物品栈上的 {@code western_cowboy:warden_lockpick} 数据组件。
     * 3.4.29 起谓词再叠加本地观察者判定 {@link com.cowboymod.warden.client.WardenClient#isWardenView()}：
     * 只有监守者本人看得到 sculk 开锁器，其他杀手/平民一律回退 wathe 原版模型。
     * 注意 {@code BlockModel.getItemOverrides} 不继承 parent 的 overrides，覆盖
     * wathe 父模型无效。
     */
    private static void registerLockpickPack() {
        FabricLoader.getInstance().getModContainer(CowboyMod.MOD_ID).ifPresent(container ->
                ResourceManagerHelper.registerBuiltinResourcePack(
                        ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "warden_lockpick"),
                        container,
                        Component.literal("Western Cowboy - Warden Lockpick (Warden only)"),
                        ResourcePackActivationType.ALWAYS_ENABLED));
    }

    /**
     * 监守者专属开锁器皮肤的模型谓词：物品栈必须带
     * {@link com.cowboymod.warden.WardenItems#WARDEN_LOCKPICK} 组件，且本地观察者必须是
     * 正在对局中的监守者（{@link com.cowboymod.warden.client.WardenClient#isWardenView()}）。
     * 其他玩家即使看到监守者尸体上的开锁器，也回退原版模型。
     */
    private static void registerLockpickSkin() {
        ItemProperties.register(TMMItems.LOCKPICK,
                ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "warden"),
                (stack, level, entity, seed) ->
                        com.cowboymod.warden.WardenItems.isWardenLockpick(stack)
                                && com.cowboymod.warden.client.WardenClient.isWardenView()
                                ? 1.0F : 0.0F);
    }

}
