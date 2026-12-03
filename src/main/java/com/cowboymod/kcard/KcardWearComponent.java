package com.cowboymod.kcard;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.Nullable;
import org.ladysnake.cca.api.v3.component.ComponentKey;
import org.ladysnake.cca.api.v3.component.ComponentRegistry;
import org.ladysnake.cca.api.v3.component.sync.AutoSyncedComponent;

/**
 * 玩家佩戴的传说K卡（单卡槽 · 三位置：手腕 / 胸口 / 肩膀）。
 *
 * <p>机制（CCA 6.1.3，零 mixin）：
 * <ul>
 *   <li><b>持久化</b>＝CCA 自带 NBT 钩子——{@code writeToNbt}/{@code readFromNbt} 由 MixinEntity 接进
 *       玩家 playerdata（writeNbt RETURN 追加 / readNbt 之后读取），单机与服务器都活；</li>
 *   <li><b>同步</b>＝{@link AutoSyncedComponent} 且 <b>不覆写 {@code shouldSyncWith}</b>——默认语义是
 *       「本人 + 所有追踪者」（PlayerLookup.tracking），正是佩戴所需（别人也要看到）；
 *       {@code MailboxComponent} 只同步本人的写法不可照抄；</li>
 *   <li><b>全局缓存</b>（10-24 身份跟随修复）：CCA 追踪者同步覆盖不到「显示身份指向的远处玩家」，
 *       故每次写入后另发一条 {@link KcardWearSync#broadcast} 全服增量——客户端
 *       {@code KcardWearClientCache} 据此在变形者/JEB_/分裂人格等身份切换时拿到对方的卡；</li>
 *   <li><b>死亡保留</b>＝注册时 {@code RespawnCopyStrategy.ALWAYS_COPY}（见 {@link KcardWearComponents}）；</li>
 *   <li><b>只在服务端写</b>：客户端本地改不动（渲染层只读），授权链见 {@link KcardSummonService#handleWear}。</li>
 * </ul>
 */
public class KcardWearComponent implements AutoSyncedComponent {
    public static final ComponentKey<KcardWearComponent> KEY = ComponentRegistry.getOrCreate(
        ResourceLocation.fromNamespaceAndPath("western_cowboy", "kcard_wear"), KcardWearComponent.class);

    public static final byte SLOT_WRIST = 0;
    public static final byte SLOT_CHEST = 1;
    /** 槽位 2 显示名「肩膀」（M5.5 按演示模型命名；值不变，旧存档数据兼容）。 */
    public static final byte SLOT_SHOULDER = 2;

    private final Player player;
    @Nullable private KcardVariant variant;
    private byte slot = SLOT_WRIST;

    public KcardWearComponent(Player player) {
        this.player = player;
    }

    @Nullable public KcardVariant variant() {
        return variant;
    }

    public byte slot() {
        return slot;
    }

    public boolean wearing() {
        return variant != null;
    }

    /** 佩戴/换卡/换位（单卡槽：直接覆盖）。服务端调用；写完即广播（跟踪者 + 本人 + 全服缓存）。 */
    public void setWear(KcardVariant v, byte slot) {
        this.variant = v;
        this.slot = slot;
        if (player instanceof ServerPlayer) {
            KEY.sync(player);
            KcardWearSync.broadcast((ServerPlayer) player); // 10-24：显示身份跟随用的全服缓存
        }
    }

    /** 取下（幂等）。 */
    public void clearWear() {
        if (variant == null) return;
        this.variant = null;
        if (player instanceof ServerPlayer) {
            KEY.sync(player);
            KcardWearSync.broadcast((ServerPlayer) player);
        }
    }

    // ---- CCA 同步（写读对称：boolean + 变体 + 槽位） ----

    @Override
    public void writeSyncPacket(RegistryFriendlyByteBuf buf, ServerPlayer recipient) {
        buf.writeBoolean(variant != null);
        if (variant != null) {
            KcardVariant.STREAM_CODEC.encode(buf, variant);
            buf.writeByte(slot);
        }
    }

    @Override
    public void applySyncPacket(RegistryFriendlyByteBuf buf) {
        if (buf.readBoolean()) {
            this.variant = KcardVariant.STREAM_CODEC.decode(buf);
            this.slot = buf.readByte();
        } else {
            this.variant = null;
        }
    }

    // ---- CCA 持久化（进玩家 playerdata；变体走与数据组件同一份 CODEC） ----

    @Override
    public void writeToNbt(CompoundTag tag, HolderLookup.Provider provider) {
        if (variant == null) return;
        KcardVariant.CODEC.encodeStart(NbtOps.INSTANCE, variant).result().ifPresent(t -> tag.put("Variant", t));
        tag.putByte("Slot", slot);
    }

    @Override
    public void readFromNbt(CompoundTag tag, HolderLookup.Provider provider) {
        Tag t = tag.get("Variant");
        if (t == null) {
            this.variant = null;
            return;
        }
        this.variant = KcardVariant.CODEC.parse(NbtOps.INSTANCE, t).result().orElse(null);
        byte s = tag.getByte("Slot");
        this.slot = (s >= SLOT_WRIST && s <= SLOT_SHOULDER) ? s : SLOT_WRIST;
    }
}
