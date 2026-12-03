package com.cowboymod.warden.particle;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/**
 * 音波圆圈粒子参数：{@code scale} 即 {@code quadSize}（渲染宽度 = 2×scale）。
 * 3 格处 1.5（=原版音波大小），每远 3 格 +0.4。
 */
public record SonicRingParticleOptions(float scale) implements ParticleOptions {
    public static final MapCodec<SonicRingParticleOptions> CODEC = RecordCodecBuilder.mapCodec(
            instance -> instance.group(
                    Codec.FLOAT.fieldOf("scale").forGetter(SonicRingParticleOptions::scale)
            ).apply(instance, SonicRingParticleOptions::new));

    public static final StreamCodec<RegistryFriendlyByteBuf, SonicRingParticleOptions> STREAM_CODEC =
            StreamCodec.composite(
                    ByteBufCodecs.FLOAT, SonicRingParticleOptions::scale,
                    SonicRingParticleOptions::new);

    @Override
    public ParticleType<SonicRingParticleOptions> getType() {
        return WardenParticles.SONIC_RING;
    }
}
