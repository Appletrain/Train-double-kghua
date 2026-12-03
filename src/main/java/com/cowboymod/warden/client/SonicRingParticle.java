package com.cowboymod.warden.client;

import com.cowboymod.warden.particle.SonicRingParticleOptions;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.client.particle.TextureSheetParticle;

/**
 * 原版音波圆圈的可缩放版本（3.4.45）。
 *
 * <p>贴图复用 {@code minecraft:sonic_boom_0..15}（见
 * {@code assets/western_cowboy/particles/sonic_ring.json}）。行为对齐
 * {@code HugeExplosionParticle}/{@code SonicBoomParticle}：原地不动、16t 生命周期、
 * 每 tick 换一帧、全亮渲染。
 */
public class SonicRingParticle extends TextureSheetParticle {
    private final SpriteSet sprites;

    protected SonicRingParticle(ClientLevel level, double x, double y, double z,
                                float scale, SpriteSet sprites) {
        super(level, x, y, z);
        this.sprites = sprites;
        this.lifetime = 16;
        this.quadSize = scale;
        this.hasPhysics = false;
        this.setSpriteFromAge(sprites);
    }

    @Override
    public void tick() {
        this.xo = this.x;
        this.yo = this.y;
        this.zo = this.z;
        if (this.age++ >= this.lifetime) {
            this.remove();
            return;
        }
        this.setSpriteFromAge(this.sprites);
    }

    @Override
    public int getLightColor(float partialTick) {
        // 与 SonicBoomParticle 一致：全亮，不受场景光照影响
        return 15728880;
    }

    @Override
    public ParticleRenderType getRenderType() {
        return ParticleRenderType.PARTICLE_SHEET_LIT;
    }

    public record Provider(SpriteSet sprites) implements ParticleProvider<SonicRingParticleOptions> {
        @Override
        public Particle createParticle(SonicRingParticleOptions options, ClientLevel level,
                                       double x, double y, double z,
                                       double xSpeed, double ySpeed, double zSpeed) {
            return new SonicRingParticle(level, x, y, z, options.scale(), this.sprites);
        }
    }
}
