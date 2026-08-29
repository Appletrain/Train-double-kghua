package com.cowboymod.client;

import com.cowboymod.CowboyMod;
import com.cowboymod.actor.client.ActorClient;
import com.cowboymod.entity.CowboyPuppetEntity;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.resources.ResourceLocation;

public class CowboyModClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        CowboyMod.LOGGER.info("Western Cowboy client initializing...");
        CowboyDuelHud.register();
        SkinIconExporter.init();
        // 演员/影帝下线（2.1.7）：客户端注册必须与服务端 payload type 注册同步包住——
        // 2.1.7/2.1.8 曾漏包导致客户端启动崩（actor_disguise 无 payload type 却注册 handler）
        if (CowboyMod.ENABLE_ACTOR_ROLES) {
            ActorClient.register();
        }

        EntityRendererRegistry.register(CowboyMod.COWBOY_PUPPET, ctx ->
                new EntityRenderer<CowboyPuppetEntity>(ctx) {
                    @Override public ResourceLocation getTextureLocation(CowboyPuppetEntity e) { return null; }
                    @Override public void render(CowboyPuppetEntity e, float yaw, float tickDelta,
                                                   PoseStack ms, MultiBufferSource vcp, int light) {}
                });

        CowboyMod.LOGGER.info("Western Cowboy client ready!");

        // Initialize Vengeance Agent client (HuaRoleMods addon)
        new xiao.hua.HuarolemodsClient().onInitializeClient();
    }
}
