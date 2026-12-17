package com.cowboymod.knife.client;

import com.cowboymod.knife.KgRevolver;
import io.wifi.starrailexpress.client.SREClient;
import io.wifi.starrailexpress.client.particle.HandParticle;
import io.wifi.starrailexpress.util.HPManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

/**
 * kg 左轮开枪时压掉上游第一人称「手上枪口图」（替代 KgRevolverHandParticleMixin）。
 *
 * <p>SRE 的 {@code SREClient.handParticleManager} 是公开静态字段，{@link HPManager#spawn}
 * 也是公开可重写方法；这里把它替换成过滤子类：手持 kg 左轮时丢弃
 * {@code RevolverItem.spawnHandParticle()} 发出的那张 {@code gunshot.png}，
 * 保留我们自己绑在枪口骨上的烟雾/火光。</p>
 */
public final class KgRevolverParticleMask {

    private KgRevolverParticleMask() {}

    public static void install() {
        ensureInstalled();
        // 再挂一层兜底：即使上游初始化顺序有变化，首个客户端 tick 也保证替换生效
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.START_CLIENT_TICK
                .register(client -> ensureInstalled());
    }

    private static void ensureInstalled() {
        if (SREClient.handParticleManager instanceof MaskingHPManager) return;
        SREClient.handParticleManager = new MaskingHPManager();
    }

    public static final class MaskingHPManager extends HPManager {
        @Override
        public void spawn(HandParticle particle) {
            LocalPlayer player = Minecraft.getInstance().player;
            if (player != null && KgRevolver.isKgRevolver(player.getMainHandItem())
                    && isGunshotParticle(particle)) {
                return;
            }
            super.spawn(particle);
        }

        private static boolean isGunshotParticle(HandParticle p) {
            if (p == null) return false;
            if (p.texture != null && p.texture.getPath().endsWith("textures/particle/gunshot.png")) {
                return true;
            }
            return p.x == 0.1F && p.y == 0.275F && p.z == -0.2F;
        }
    }
}
