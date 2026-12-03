package com.cowboymod.warden.particle;

import com.cowboymod.warden.WardenConstants;
import net.fabricmc.fabric.api.particle.v1.FabricParticleTypes;
import net.minecraft.core.Registry;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;

/**
 * 监守者自定义粒子（3.4.45）。
 *
 * <p>为什么不用原版 {@code ParticleTypes.SONIC_BOOM}：{@code SonicBoomParticle} 在构造里把
 * {@code quadSize} 硬编码为 1.5（javap 实证），无法通过参数放大，而幽匿声爆要求
 * 圆圈随距离变大。这里复用原版 16 帧贴图（{@code minecraft:sonic_boom_0..15}），
 * 只把缩放做成粒子参数。
 *
 * <p>common 端注册：在 {@code WardenServerInit.register()}（双端都会跑）里调用；客户端工厂
 * 注册见 {@code WardenClientInit}。
 */
public final class WardenParticles {
    private WardenParticles() {}

    public static final ParticleType<SonicRingParticleOptions> SONIC_RING =
            FabricParticleTypes.complex(SonicRingParticleOptions.CODEC, SonicRingParticleOptions.STREAM_CODEC);

    public static void register() {
        Registry.register(BuiltInRegistries.PARTICLE_TYPE,
                ResourceLocation.fromNamespaceAndPath(WardenConstants.MOD_ID, "sonic_ring"),
                SONIC_RING);
    }
}
