package com.cowboymod.kcard.client;

import com.cowboymod.kcard.network.KcardCabinetStateS2C;
import com.cowboymod.kcard.network.KcardOpenDisplayS2C;
import com.cowboymod.kcard.network.KcardSyncHoldingsS2C;
import com.cowboymod.kcard.network.KcardWearSyncS2C;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

/**
 * K卡客户端收包接线（与各 S2C 的 {@code register()} 成对——R3 双端清单的另一半）。
 * 由 {@link KcardClient#init()} 调用；收包在客户端线程执行 setScreen（照 NpcAiClient 先例）。
 */
public final class KcardClientNet {
    private KcardClientNet() {}

    public static void init() {
        ClientPlayNetworking.registerGlobalReceiver(KcardOpenDisplayS2C.TYPE, (payload, context) ->
            context.client().execute(() ->
                context.client().setScreen(new KcardDisplayScreen(payload.variant()))));

        // 网站持有列表回包：已开着浏览界面 → 原地刷新（「刷新」按钮/召唤核对闭环）；否则开屏（/kcard 闭环）。
        // 10-06：payload.pos ≠ 0 = 从展示柜打开 → 界面显示「展示柜」页签。
        ClientPlayNetworking.registerGlobalReceiver(KcardSyncHoldingsS2C.TYPE, (payload, context) ->
            context.client().execute(() -> {
                if (context.client().screen instanceof KcardBrowseScreen browse) {
                    browse.updateHoldings(payload.entries(), payload.pos());
                } else {
                    context.client().setScreen(new KcardBrowseScreen(payload.entries(), payload.pos()));
                }
            }));

        // 全服佩戴缓存（10-24 身份跟随）：变形者/JEB_/分裂人格切换显示身份时，
        // 渲染层按显示身份 UUID 从缓存取对方的 K 卡；与 SRE 帽子缓存同款做法。
        ClientPlayNetworking.registerGlobalReceiver(KcardWearSyncS2C.TYPE, (payload, context) ->
            context.client().execute(() -> KcardWearClientCache.apply(payload)));
        // 断线清空（防跨服务器/重连残留上一局的佩戴和展示柜快照）
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            KcardWearClientCache.clear();
            KcardCabinetClientCache.clear();
        });

        // 展示柜权威快照（网站 kcard.cabinet.state 转发）：写缓存 + 界面开着则原地刷新。
        ClientPlayNetworking.registerGlobalReceiver(KcardCabinetStateS2C.TYPE, (payload, context) ->
            context.client().execute(() -> {
                KcardCabinetClientCache.put(payload);
                if (context.client().screen instanceof KcardBrowseScreen browse) {
                    browse.onCabinetState(payload);
                }
            }));
    }
}
