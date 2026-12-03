package com.cowboymod.modifier.voice;

import com.cowboymod.modifier.CowboyModifiers;
import com.cowboymod.modifier.ModifierUtil;
import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.events.EntitySoundPacketEvent;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.LocationalSoundPacketEvent;
import de.maxhenkel.voicechat.api.events.SoundPacketEvent;
import de.maxhenkel.voicechat.api.events.VoiceDistanceEvent;
import io.wifi.starrailexpress.cca.SREGameWorldComponent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.phys.Vec3;
import org.agmas.noellesroles.content.item.RadioItem;
import org.agmas.noellesroles.role.ModRoles;

/**
 * 缄默：说话与听力的传播距离都截到最远 8 格（对讲机完全不受影响）。
 *
 * <p>纯服务端语音包过滤，不改发送端、不重发语音，避免和上游
 * {@code NoellesrolesVoiceChatPlugin} / 监守者语音插件抢包。
 *
 * <h2>三层拦截</h2>
 * <ol>
 *   <li><b>{@link VoiceDistanceEvent}</b>：缄默玩家说话时把 SVC 的默认传播距离截到 8。
 *       这是普通玩家最干净的一条路（SVC 用它决定「发给哪些人」）。</li>
 *   <li><b>{@link EntitySoundPacketEvent}</b>（实体语音包）：按收发双方真实眼距再兜一层
 *       ——接收者有缄默 → 8；发送者有缄默 → 8。</li>
 *   <li><b>{@link LocationalSoundPacketEvent}</b>（定位语音包）：大嗓门/指挥官/对讲机
 *       都把语音改成了定位包，只监听实体包会漏。按 {@code getPosition()} 与接收者眼距判定。</li>
 * </ol>
 *
 * <h2>放行（用户口径：对讲机不被影响）</h2>
 * <ul>
 *   <li>{@code SOURCE_GROUP} 组语音。</li>
 *   <li>发送者在对讲机组 {@link RadioItem#RADIO_GROUP} 里。</li>
 * </ul>
 * <b>不</b>按 {@code SOURCE_PLUGIN} 整体放行：大嗓门/指挥官的定位包同样是插件发的，
 * 整体放行会让缄默直接失效。
 *
 * <h2>大嗓门叠加</h2>
 * 大嗓门的被动 2× 被缄默抵消 → 回到正常 {@code api.getVoiceChatDistance()}（约 18）；
 * 身上有幸运效果（技能 8×）时 → 18×8。听力这边不受角色影响，仍是 8。
 *
 * <h2>已知限制</h2>
 * 上游插件（大嗓门/指挥官/对讲机）是「取消麦克风事件后自己重发定位包」，这类包若
 * {@code getSenderConnection()} 为空则无法归属到某个玩家——此时放行（宁可让缄默少截一层，
 * 也不能误伤对讲机/无线电）。普通玩家的接近语音不受影响。
 */
public class VoiceFilterPlugin implements VoicechatPlugin {

    public static final String PLUGIN_ID = "western_cowboy:modifier_voice";

    /** 缄默的硬上限（用户原话「最远 8 格」）。 */
    private static final double SILENCE_DISTANCE = 8.0D;

    /** 仅服务端非 null。 */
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
        registration.registerEvent(VoiceDistanceEvent.class, VoiceFilterPlugin::onVoiceDistance);
        registration.registerEvent(EntitySoundPacketEvent.class, VoiceFilterPlugin::onEntitySoundPacket);
        registration.registerEvent(LocationalSoundPacketEvent.class, VoiceFilterPlugin::onLocationalSoundPacket);
    }

    // ------------------------------------------------------------------ 默认传播距离

    private static void onVoiceDistance(VoiceDistanceEvent event) {
        ServerPlayer sender = playerOf(event.getSenderConnection());
        if (sender == null || !ModifierUtil.has(sender, CowboyModifiers.SILENCE)) return;
        double limit = senderLimit(sender);
        if (event.getDistance() > limit) event.setDistance((float) limit);
    }

    // ------------------------------------------------------------------ 实体语音包

    private static void onEntitySoundPacket(EntitySoundPacketEvent event) {
        if (SoundPacketEvent.SOURCE_GROUP.equals(event.getSource())) return;

        ServerPlayer sender = playerOf(event.getSenderConnection());
        ServerPlayer receiver = playerOf(event.getReceiverConnection());
        if (sender == null || receiver == null || sender == receiver) return;
        if (isRadio(sender)) return;

        double allowed = allowedDistance(sender, receiver);
        if (allowed >= Double.MAX_VALUE) return;
        if (sender.getEyePosition().distanceTo(receiver.getEyePosition()) > allowed) {
            event.cancel();
        }
    }

    // ------------------------------------------------------------------ 定位语音包

    private static void onLocationalSoundPacket(LocationalSoundPacketEvent event) {
        if (SoundPacketEvent.SOURCE_GROUP.equals(event.getSource())) return;

        ServerPlayer receiver = playerOf(event.getReceiverConnection());
        if (receiver == null) return;
        // 无法归属发送者的插件重发包（见类注释「已知限制」）：放行
        ServerPlayer sender = playerOf(event.getSenderConnection());
        if (sender == null || sender == receiver) return;
        if (isRadio(sender)) return;

        double allowed = allowedDistance(sender, receiver);
        if (allowed >= Double.MAX_VALUE) return;

        var pos = event.getPacket().getPosition();
        Vec3 packetPos = new Vec3(pos.getX(), pos.getY(), pos.getZ());
        if (packetPos.distanceTo(receiver.getEyePosition()) > allowed) {
            event.cancel();
        }
    }

    // ------------------------------------------------------------------ 工具

    /** 收发双方取更严的那个上限；都无缄默返回 {@code Double.MAX_VALUE}。 */
    private static double allowedDistance(ServerPlayer sender, ServerPlayer receiver) {
        double allowed = Double.MAX_VALUE;
        if (ModifierUtil.has(sender, CowboyModifiers.SILENCE)) {
            allowed = Math.min(allowed, senderLimit(sender));
        }
        if (ModifierUtil.has(receiver, CowboyModifiers.SILENCE)) {
            allowed = Math.min(allowed, SILENCE_DISTANCE);
        }
        return allowed;
    }

    /**
     * 缄默发送者的说话上限：普通玩家 8 格；大嗓门回到正常语音距离（幸运效果时 8×）。
     */
    private static double senderLimit(ServerPlayer sender) {
        VoicechatServerApi api = serverApi;
        double normal = api != null ? api.getVoiceChatDistance() : 18.0D;
        SREGameWorldComponent gameWorld = SREGameWorldComponent.KEY.get(sender.level());
        boolean noisemaker = gameWorld != null && gameWorld.isRole(sender, ModRoles.NOISEMAKER);
        if (!noisemaker) return SILENCE_DISTANCE;
        return sender.hasEffect(MobEffects.LUCK) ? normal * 8.0D : normal;
    }

    private static boolean isRadio(ServerPlayer sender) {
        return RadioItem.RADIO_GROUP.contains(sender.getUUID());
    }

    private static ServerPlayer playerOf(VoicechatConnection connection) {
        if (connection == null || connection.getPlayer() == null) return null;
        return connection.getPlayer().getPlayer() instanceof ServerPlayer player ? player : null;
    }
}
