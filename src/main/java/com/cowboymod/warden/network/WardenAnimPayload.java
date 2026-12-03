package com.cowboymod.warden.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/**
 * 监守者动画事件（S2C，3.4.5）：广播给同一维度所有玩家。
 *
 * <ul>
 *   <li>kind=0 共鸣开始·全场版（尖啸体储存愤怒 ≥300：所有人看整段出场动画 + 硬控）；</li>
 *   <li>kind=1 共鸣结束/清理（立即收回镜头与自定义模型）；</li>
 *   <li>kind=2 手臂攻击（0.54167s；两臂套用同一 rot.x）；</li>
 *   <li>kind=3 共鸣开始·私人版（储存愤怒 &lt;300：同维度都收到；只有监守者本人锁镜头/硬控，
 *       附近玩家各自原视角也能看到同一段动画）；</li>
 *   <li>kind=4 / kind=5 愤怒 ≥600 专属音乐开始 / 停止（全场）。</li>
 * </ul>
 *
 * 共鸣开始包携带监守者落点（脚底）与身体朝向：服务端只算一次，
 * 所有客户端用同一组参数算镜头，保证全场看到完全相同的机位/路径。
 * 其余事件这两个字段为 0。
 *
 * 时间基准：客户端以「收到包的本地 gameTime」为起点（不用服务端 tick，避免时钟偏差）。
 * 攻击由服务端在 CD 校验通过后才广播，因此 CD 期间的点击不会产生动画。
 */
public record WardenAnimPayload(byte kind, UUID playerId,
                                double anchorX, double anchorY, double anchorZ,
                                float bodyYaw) implements CustomPacketPayload {
    public static final byte KIND_RESONANCE_START = 0;
    public static final byte KIND_RESONANCE_STOP = 1;
    public static final byte KIND_ATTACK = 2;
    /** 私人版共鸣开始（<300）：只发给监守者本人，客户端同样用第三人称固定机位。 */
    public static final byte KIND_RESONANCE_START_PRIVATE = 3;
    public static final byte KIND_MUSIC_START = 4;
    public static final byte KIND_MUSIC_STOP = 5;

    public static final ResourceLocation ID =
            ResourceLocation.fromNamespaceAndPath("western_cowboy", "warden_anim");
    public static final Type<WardenAnimPayload> TYPE = new Type<>(ID);

    public static final StreamCodec<RegistryFriendlyByteBuf, WardenAnimPayload> CODEC = StreamCodec.of(
            (buf, payload) -> {
                buf.writeByte(payload.kind());
                buf.writeUUID(payload.playerId());
                buf.writeDouble(payload.anchorX());
                buf.writeDouble(payload.anchorY());
                buf.writeDouble(payload.anchorZ());
                buf.writeFloat(payload.bodyYaw());
            },
            buf -> new WardenAnimPayload(buf.readByte(), buf.readUUID(),
                    buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readFloat()));

    /** 非共鸣事件（结束/攻击）：不带落点信息。 */
    public WardenAnimPayload(byte kind, UUID playerId) {
        this(kind, playerId, 0.0D, 0.0D, 0.0D, 0.0F);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
