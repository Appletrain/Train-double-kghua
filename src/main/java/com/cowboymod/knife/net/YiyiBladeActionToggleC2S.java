package com.cowboymod.knife.net;

import com.cowboymod.CowboyMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * 一一刃「动作开 / 动作关」（C2S，3.4.88）。
 *
 * <p>用户口径（2026-11-11 第五条）：开关只影响<b>第三人称外放</b>——开启时别人能看到的
 * 作者动作，关闭时退回上游静态 {@code _in_hand} 模型 + 原版持刀姿势。开关是<b>按玩家</b>的，
 * 由服务端 {@code YiyiBladeActionStore} 持久化后全量同步给所有客户端。
 *
 * @param enabled 目标状态（不是「切换」——避免两端状态不同步时点一次跳两下）
 */
public record YiyiBladeActionToggleC2S(boolean enabled) implements CustomPacketPayload {

    public static final ResourceLocation ID =
            ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "yiyi_blade_action");
    public static final Type<YiyiBladeActionToggleC2S> TYPE = new Type<>(ID);

    public static final StreamCodec<RegistryFriendlyByteBuf, YiyiBladeActionToggleC2S> CODEC =
            StreamCodec.of(
                    (buf, payload) -> buf.writeBoolean(payload.enabled()),
                    buf -> new YiyiBladeActionToggleC2S(buf.readBoolean()));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
