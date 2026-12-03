package com.kghua.npcai.network;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * 客户端 → 服务端：右键模型 NPC（S3）。
 *
 * <p>两条来路（都是右击同一逻辑方块 {@code western_cowboy:npc_model}）：
 * <ul>
 *   <li>基部/选中盒内命中 → 原版交互链直通服务端 {@code NpcModelBlock.useWithoutItem}
 *       （服务端直接 dispatch，不发本包）；</li>
 *   <li>动画四肢/手机伸出选中盒之外的部分 → 客户端补命中 NpcModelClickHandler 发本包
 *       （{@code pos} = 模型 NPC 方块位置，客户端已按射线仲裁确认是模型本体）。</li>
 * </ul>
 *
 * <p>安全口径：客户端只上报「点了哪个方块」，能不能开什么面板由服务端
 * {@link com.kghua.npcai.service.NpcPanelService#dispatch} 按方块类型、距离、手持物与
 * 权限名单权威判定——改包只能喊「我要开这个模型 NPC」，过不了服务端校验拿不到面板。
 *
 * <p>坐标用 {@code BlockPos.asLong}（二进制 long 传输，无 JSON 的 53 位精度问题；
 * 与网站通信时才拆 dimension + x/y/z 小整数）。
 */
public record NpcInteractC2S(long pos) implements CustomPacketPayload {
    public static final ResourceLocation ID =
        ResourceLocation.fromNamespaceAndPath("western_cowboy", "npc_interact");
    public static final Type<NpcInteractC2S> TYPE = new Type<>(ID);

    public static final StreamCodec<RegistryFriendlyByteBuf, NpcInteractC2S> CODEC = StreamCodec.of(
        (buf, p) -> buf.writeLong(p.pos),
        buf -> new NpcInteractC2S(buf.readLong())
    );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** 便捷：取回方块坐标。 */
    public BlockPos blockPos() {
        return BlockPos.of(pos);
    }
}
