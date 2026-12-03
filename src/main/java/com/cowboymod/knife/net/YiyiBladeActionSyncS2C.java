package com.cowboymod.knife.net;

import com.cowboymod.CowboyMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 一一刃动作开关的全量快照（S2C，3.4.88）。
 *
 * <p>登录时 + 任何人的开关变化后，服务端把「谁关掉了」整张表推给所有客户端。
 * 客户端 {@code YiyiBladeActionClient} 先清空再写入，所以<b>重新打开</b>也能正确恢复
 * （只发增量的话，重新打开的人会一直留在客户端的「已关闭」集合里）。
 *
 * @param states UUID → 是否开启；只包含<b>关闭</b>的玩家（缺省 = 开），避免包体随人数膨胀
 */
public record YiyiBladeActionSyncS2C(Map<UUID, Boolean> states) implements CustomPacketPayload {

    public static final ResourceLocation ID =
            ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "yiyi_blade_action_sync");
    public static final Type<YiyiBladeActionSyncS2C> TYPE = new Type<>(ID);

    public static final StreamCodec<RegistryFriendlyByteBuf, YiyiBladeActionSyncS2C> CODEC =
            StreamCodec.of(
                    (buf, payload) -> {
                        buf.writeVarInt(payload.states().size());
                        payload.states().forEach((uuid, enabled) -> {
                            buf.writeUUID(uuid);
                            buf.writeBoolean(enabled);
                        });
                    },
                    buf -> {
                        int n = buf.readVarInt();
                        Map<UUID, Boolean> map = new HashMap<>(Math.max(4, n * 2));
                        for (int i = 0; i < n; i++) {
                            map.put(buf.readUUID(), buf.readBoolean());
                        }
                        return new YiyiBladeActionSyncS2C(map);
                    });

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
