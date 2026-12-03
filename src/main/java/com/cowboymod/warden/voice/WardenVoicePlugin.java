package com.cowboymod.warden.voice;

import com.cowboymod.warden.WardenConstants;
import com.cowboymod.warden.WardenSoundLedger;
import com.cowboymod.warden.client.WardenVoiceClient;
import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.events.EntitySoundPacketEvent;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.MicrophonePacketEvent;
import de.maxhenkel.voicechat.api.events.SoundPacketEvent;
import de.maxhenkel.voicechat.api.packets.EntitySoundPacket;
import de.maxhenkel.voicechat.api.packets.MicrophonePacket;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

/**
 * 语音声音来源（方案 §7.2-5）+ 监守者特殊语音听距（用户 2026-10-19 口径）。
 *
 * <p>监守者的语音听距跟随大/小范围听距：最大距离=大范围、满音量距离=小范围，
 * 中间线性衰减，且随耳朵购买增长。实现完全走 SVC 公开 API（无 mixin）：
 * <ul>
 *   <li>麦克风回调：对「无组、非耳语」的发送者，给大范围听距内的监守者补发一条
 *       距离=哨兵（10000）的实体语音包——OpenAL 不衰减，客户端 PCM 按曲线整形；</li>
 *   <li>接近语音事件：把原本会发给监守者的普通接近包取消，避免听到两份；</li>
 *   <li>有组/耳语的发送者一律不接管（SVC API 的 Group 没有 isOpen，无法安全区分开放组，
 *       保持原版行为，绝不泄漏封闭组语音）；其他玩家完全不受影响。</li>
 * </ul>
 *
 * <p>只在 Simple Voice Chat 存在时由 SVC 查询 voicechat entrypoint 加载；
 * 主代码不 import 本类，避免无语音模组时类加载失败。
 */
public class WardenVoicePlugin implements VoicechatPlugin {
    public static final String PLUGIN_ID = "western_cowboy:warden_voice";

    /** 仅服务端非 null（客户端拿到的是 VoicechatClientApi）。 */
    private static volatile VoicechatServerApi serverApi;

    @Override
    public String getPluginId() {
        return PLUGIN_ID;
    }

    @Override
    public void initialize(VoicechatApi api) {
        serverApi = api instanceof VoicechatServerApi server ? server : null;
    }

    @Override
    public void registerEvents(EventRegistration registration) {
        registration.registerEvent(MicrophonePacketEvent.class, WardenVoicePlugin::onMicrophone);
        registration.registerEvent(EntitySoundPacketEvent.class, WardenVoicePlugin::onEntitySoundPacket);

        // 客户端音量整形只在客户端注册（专用服务端不加载 Minecraft 客户端类）。
        if (FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT) {
            WardenVoiceClient.register(registration);
        }
    }

    private static void onMicrophone(MicrophonePacketEvent event) {
        VoicechatConnection sender = event.getSenderConnection();
        if (sender == null || sender.getPlayer() == null) return;
        if (!(sender.getPlayer().getPlayer() instanceof ServerPlayer player)) return;

        // 声音账本：无论是否扩展听距都要记录（愤怒/显形/圆圈都依赖它）。
        WardenSoundLedger.markVoice(player);

        VoicechatServerApi api = serverApi;
        if (api == null) return;
        MicrophonePacket packet = event.getPacket();
        if (packet == null || packet.isWhispering()) return;
        // 组语音/耳语保持原版（API 无法区分开放组与封闭组，见类注释）。
        if (sender.isInGroup() || sender.isDisabled() || !sender.isInstalled()) return;

        Vec3 senderEyes = player.getEyePosition();
        for (WardenVoiceState.Target target : WardenVoiceState.targets()) {
            ServerPlayer warden = target.player();
            if (warden == player) continue;
            if (!warden.level().dimension().equals(player.level().dimension())) continue;
            if (senderEyes.distanceTo(warden.getEyePosition()) > target.largeRadius()) continue;

            VoicechatConnection receiver = api.getConnectionOf(warden.getUUID());
            if (receiver == null || receiver.isDisabled() || !receiver.isInstalled()) continue;

            EntitySoundPacket extended = packet.entitySoundPacketBuilder()
                    .entityUuid(player.getUUID())
                    .whispering(false)
                    .distance(WardenConstants.VOICE_EXTENDED_DISTANCE)
                    .build();
            api.sendEntitySoundPacketTo(receiver, extended);
        }
    }

    /**
     * 原版接近语音包：发给监守者的那份取消掉（改用上面带哨兵距离的包）。
     * 只处理 SOURCE_PROXIMITY + 非耳语 + 无组发送者，与补发条件严格一致。
     */
    private static void onEntitySoundPacket(EntitySoundPacketEvent event) {
        if (serverApi == null) return;
        if (!SoundPacketEvent.SOURCE_PROXIMITY.equals(event.getSource())) return;

        EntitySoundPacket packet = event.getPacket();
        if (packet == null || packet.isWhispering()) return;

        VoicechatConnection sender = event.getSenderConnection();
        if (sender == null || sender.getPlayer() == null) return;
        if (sender.isInGroup() || sender.isDisabled() || !sender.isInstalled()) return;

        VoicechatConnection receiver = event.getReceiverConnection();
        if (receiver == null || receiver.getPlayer() == null) return;
        if (!(receiver.getPlayer().getPlayer() instanceof ServerPlayer warden)) return;
        if (!WardenVoiceState.isWarden(warden.getUUID())) return;

        event.cancel();
    }
}
