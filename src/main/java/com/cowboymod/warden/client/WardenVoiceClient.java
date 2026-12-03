package com.cowboymod.warden.client;

import com.cowboymod.warden.WardenConstants;
import de.maxhenkel.voicechat.api.events.ClientReceiveSoundEvent;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * 监守者语音听距的客户端音量整形。
 *
 * <p>服务端给监守者发的是「距离哨兵={@link WardenConstants#VOICE_EXTENDED_DISTANCE}」的
 * 实体语音包：OpenAL 自身不衰减、也不会被客户端按 18 格丢弃；实际曲线在 PCM 上算：
 * <pre>
 *   d &lt;= small          → 1.0（满音量）
 *   small &lt; d &lt; large   → (large - d) / (large - small)（线性渐弱）
 *   d &gt;= large          → 0（静音）
 * </pre>
 * 只有本地是监守者视角时才处理；其他玩家的语音包距离不是哨兵，完全不受影响。
 *
 * <p>本类只在客户端加载（{@code WardenVoicePlugin} 用 EnvType.CLIENT 门控注册），
 * 避免专用服务端解析到 Minecraft 客户端类。
 */
public final class WardenVoiceClient {
    private WardenVoiceClient() {}

    public static void register(EventRegistration registration) {
        registration.registerEvent(ClientReceiveSoundEvent.EntitySound.class, WardenVoiceClient::onEntitySound);
    }

    private static void onEntitySound(ClientReceiveSoundEvent.EntitySound event) {
        if (event == null || !WardenVoiceClientState.active()) return;
        // 只处理监守者专属的「扩展听距」实体音包；普通接近/组/耳语语音不碰。
        if (Math.abs(event.getDistance() - WardenConstants.VOICE_EXTENDED_DISTANCE) > 0.5F) return;

        short[] audio = event.getRawAudio();
        if (audio == null || audio.length == 0) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;
        Entity sender = mc.level.getPlayerByUUID(event.getEntityId());
        if (sender == null) return;

        Vec3 from = sender.getEyePosition();
        Vec3 to = mc.player.getEyePosition();
        double distance = from.distanceTo(to);
        double small = WardenVoiceClientState.smallRadius();
        double large = WardenVoiceClientState.largeRadius();

        float gain;
        if (distance <= small) {
            gain = 1.0F;
        } else if (distance >= large || large <= small) {
            gain = 0.0F;
        } else {
            gain = (float) ((large - distance) / (large - small));
        }
        if (gain >= 0.999F) return; // 满音量：直接用原始音频

        short[] scaled = new short[audio.length];
        for (int i = 0; i < audio.length; i++) {
            scaled[i] = (short) (audio[i] * gain);
        }
        event.setRawAudio(scaled);
    }
}
