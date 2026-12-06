package com.cowboymod.kcard;

import com.cowboymod.CowboyMod;
import com.cowboymod.kcard.network.KcardActionC2S;
import com.cowboymod.kcard.network.KcardCabinetActionC2S;
import com.cowboymod.kcard.network.KcardCabinetStateS2C;
import com.cowboymod.kcard.network.KcardOpenDisplayS2C;
import com.cowboymod.kcard.network.KcardSyncHoldingsS2C;
import com.cowboymod.kcard.network.KcardWearC2S;
import com.cowboymod.kcard.network.KcardWearSyncS2C;
import com.kghua.npcai.webbridge.CommandDispatcher;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;

/**
 * K卡模块注册入口（双侧）。由 {@link CowboyMod#onInitialize()} 调用。
 * 物品/组件注册与顺序无关，但必须在两侧都跑——只挂客户端或只挂服务端都会出「半边可见」问题。
 */
public final class KcardMod {
    private KcardMod() {}

    /** 单物品承载 252 种变体（21 卡 × 3 烫色 × 4 卡背），变体走数据组件。 */
    public static final Item KCARD = new KcardItem();

    public static void register() {
        KcardCatalog.ensureLoaded(); // 启动即加载卡名表，加载失败只 WARN 不阻断
        Registry.register(BuiltInRegistries.ITEM,
            ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "kcard"), KCARD);
        KcardComponents.register();
        KcardOpenDisplayS2C.register();   // 展示界面 S2C 类型（双侧；客户端解码所需）
        KcardSyncHoldingsS2C.register();  // 持有列表 S2C（网站回包方向；浏览界面数据源）
        KcardActionC2S.register();        // 刷新/召唤/开面板 C2S（含服务端接收器）
        KcardWearC2S.register();          // 佩戴/换位/取下 C2S（含服务端接收器）
        KcardWearSyncS2C.register();      // 全服佩戴全局缓存 S2C（10-24 身份跟随：变形者/JEB_ 等）
        KcardWearSync.register();         // 进服全量快照 / 离线删除（服务端事件）
        KcardCabinetStateS2C.register();  // 展示柜快照 S2C（10-06；界面展示柜页签数据源）
        KcardCabinetActionC2S.register(); // 展示柜租位/放卡 C2S（10-06；含服务端接收器）
        KcardCommand.register();          // 游戏内入口 /kcard（无权限门槛、只查自己）
        // 网站 → mod：kcard.holdings（只读回环，见 KcardWebHandler；注册进 npcai 的统一分发表，
        // 依赖方向 cowboymod → npcai 是既有约定，KRewardReporter/SkinIconUploadPacket 先例）
        CommandDispatcher.register("kcard.holdings", new KcardWebHandler());
        // 网站 → mod：展示柜四命令（10-06）：state=权威快照写 BE+转发界面、
        // rentAck/displayAck=定向提示、brokenAck=确认拆柜退款（移除断线补发队列条目）
        com.cowboymod.kcard.cabinet.KcardCabinetHandler cabinetHandler =
            new com.cowboymod.kcard.cabinet.KcardCabinetHandler();
        CommandDispatcher.register("kcard.cabinet.state", cabinetHandler);
        CommandDispatcher.register("kcard.cabinet.rentAck", cabinetHandler);
        CommandDispatcher.register("kcard.cabinet.displayAck", cabinetHandler);
        CommandDispatcher.register("kcard.cabinet.brokenAck", cabinetHandler);
        // 展示柜拆毁链路（10-06）：BEFORE=仅管理员可拆门闸、AFTER=退款事件入队上报、
        // onReady=断线补发（磁盘队列在 CabinetBreakReporter 内；防爆/防活塞在方块 properties）
        com.kghua.npcai.block.CabinetBreakReporter.register();
        com.kghua.npcai.webbridge.WebBridge.addOnDisconnect(KcardOwnershipCache::invalidateAll);
        net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
            KcardOwnershipCache.clearPlayer(handler.getPlayer().getUUID()));
        net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents.AFTER_PLAYER_CHANGE_WORLD.register(
            (player, origin, destination) -> KcardOwnershipCache.clearPlayer(player.getUUID()));
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (server.getTickCount() % 20 != 0) return;
            for (java.util.UUID id : KcardOwnershipCache.expirePending()) {
                net.minecraft.server.level.ServerPlayer player = server.getPlayerList().getPlayer(id);
                if (player != null) player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                    "§cK卡权威核对超时；请重试，并确认网站已支持原样rid及version回复"), false);
            }
        });
        // 不加创造栏（防白嫖，用户拍板默认口径⑥）；OP /give 可用，测试期即靠它取卡
    }
}
