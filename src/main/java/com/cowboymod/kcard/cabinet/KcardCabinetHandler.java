package com.cowboymod.kcard.cabinet;

import com.cowboymod.kcard.network.KcardCabinetStateS2C;
import com.google.gson.JsonObject;
import com.kghua.npcai.block.CabinetBreakReporter;
import com.kghua.npcai.block.KcardDisplayCabinetBlockEntity;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.WebException;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * 网站 → mod：展示柜下行命令（10-06 起；11-11 改为 mod 本地权威）。
 *
 * <ul>
 *   <li>{@code kcard.cabinet.state}：<b>只当「面板打开信号」</b>——槽位内容一律从 BE 读取后
 *       重新打包发给发起人。网站回包里的旧付费租约 / 价格 / 余额不再写 BE（否则每次开柜
 *       都会把本地免费展示覆盖掉）；</li>
 *   <li>{@code kcard.cabinet.rentAck} / {@code displayAck}：旧付费链路遗留命令。新客户端不再
 *       上行 rent/display 事件，正常不会收到；保留解析仅作向后兼容；</li>
 *   <li>{@code kcard.cabinet.brokenAck}：拆柜退款完成 → 移除 {@link CabinetBreakReporter}
 *       队列条目（旧付费租约的退款收尾；免费展示无退款）。</li>
 * </ul>
 *
 * <p>玩家离线 → 静默忽略；下一次重开柜子会重新 query 到最新状态。单条脏数据只跳过不拖垮整包。
 */
public class KcardCabinetHandler implements CommandDispatcher.Handler {

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        return switch (cmd) {
            case "kcard.cabinet.state" -> state(server, args);
            case "kcard.cabinet.rentAck" -> actAck(server, args, true);
            case "kcard.cabinet.displayAck" -> actAck(server, args, false);
            case "kcard.cabinet.brokenAck" -> brokenAck(server, args);
            default -> throw new WebException("E_VALIDATION", "未知命令: " + cmd);
        };
    }

    /**
     * 面板打开信号（11-11）：网站回包里的 slots/coins/prices <b>一律不采信</b>，
     * 槽位从 BE 读取后重新打包发给发起人；网站只负责「让面板打开」与「持有列表」。
     */
    private JsonObject state(MinecraftServer server, JsonObject args) {
        ServerPlayer player = playerOf(server, args);
        if (player == null) return note("玩家不在线，忽略");
        String dim = str(args, "dimension");
        if (!player.level().dimension().location().toString().equals(dim)) {
            return note("维度不符，忽略");   // 防错投（玩家换了维度还开着旧面板）
        }
        BlockPos bp = pos(args);
        long now = System.currentTimeMillis();
        String me = player.getGameProfile().getName();

        KcardCabinetStateS2C.CabinetSlot[] slots =
            new KcardCabinetStateS2C.CabinetSlot[KcardCabinetStateS2C.SLOTS];
        if (player.level().getBlockEntity(bp) instanceof KcardDisplayCabinetBlockEntity cab) {
            for (int i = 0; i < KcardCabinetStateS2C.SLOTS; i++) {
                KcardDisplayCabinetBlockEntity.Slot s = cab.slot(i);
                if (s == null || now >= s.expiresAt()) continue;   // 过期视作空位
                slots[i] = new KcardCabinetStateS2C.CabinetSlot(
                    s.owner(), s.cardId(), s.level(), s.finish(), s.back(), s.fx(),
                    s.expiresAt(), s.pricePerDay());
                // 旧版付费租约纳进规则：其到期后再按新规则进入 12 小时冷却
                if (me.equals(s.owner())) {
                    KcardCabinetDisplayRules.adoptDisplay(me, s.expiresAt());
                }
            }
        }

        long cd = KcardCabinetDisplayRules.cooldownUntil(me, now);
        ServerPlayNetworking.send(player, new KcardCabinetStateS2C(
            bp.asLong(), -1L, new int[KcardCabinetStateS2C.SLOTS], slots, cd));
        return note("已下发展示柜状态: " + me);
    }

    /** rentAck / displayAck：成功 → 文案 + 余额；失败 → 网站中文原因原文。 */
    private JsonObject actAck(MinecraftServer server, JsonObject args, boolean rent) {
        ServerPlayer player = playerOf(server, args);
        if (player == null) return note("玩家不在线，忽略");
        boolean ok = args.has("ok") && args.get("ok").getAsBoolean();
        if (ok) {
            int slot = args.has("slot") ? args.get("slot").getAsInt() : -1;
            String where = slotWhere(slot);
            if (rent) {
                String coinsMsg = args.has("coins") && args.get("coins").getAsLong() >= 0
                    ? "（余额 " + args.get("coins").getAsLong() + " K币）" : "";
                player.displayClientMessage(Component.literal(
                    "§a已租用展示位" + where + coinsMsg), false);
            } else {
                boolean clear = !args.has("cardId") || args.get("cardId").getAsString().isEmpty();
                player.displayClientMessage(Component.literal(
                    clear ? "§7已取下展示卡" + where : "§a已放置展示卡" + where), false);
            }
        } else {
            String msg = str(args, "msg");
            player.displayClientMessage(Component.literal(
                "§c" + (msg.isEmpty() ? "操作失败，请稍后重试" : msg)), false);
        }
        return note("ack 已送达: " + player.getGameProfile().getName());
    }

    /** 拆柜退款完成：此刻才允许从磁盘队列移除（之前每轮重连都会重发，网站幂等）。 */
    private JsonObject brokenAck(MinecraftServer server, JsonObject args) {
        String rid = str(args, "rid");
        CabinetBreakReporter.Entry e = CabinetBreakReporter.take(rid);
        int refunds = args.has("refunds") && args.get("refunds").isJsonArray()
            ? args.getAsJsonArray("refunds").size() : 0;
        if (e != null && !e.breaker().isEmpty()) {
            ServerPlayer p = server.getPlayerList().getPlayerByName(e.breaker());
            if (p != null) {
                p.displayClientMessage(Component.literal(
                    refunds > 0 ? "§a展示柜已拆除：已为 " + refunds + " 个展示位退还剩余天数K币"
                                : "§7展示柜已拆除：没有需要退款的展示位"), false);
            }
        }
        return note((e != null ? "已确认" : "重复 ack，无条目") + ": " + rid);
    }

    // ---- 解析辅助 ----

    private static ServerPlayer playerOf(MinecraftServer server, JsonObject args) {
        String gameId = str(args, "gameId");
        return gameId.isEmpty() ? null : server.getPlayerList().getPlayerByName(gameId);
    }

    private static BlockPos pos(JsonObject args) {
        return new BlockPos(intOf(args, "x"), intOf(args, "y"), intOf(args, "z"));
    }

    private static String slotWhere(int slot) {
        return switch (slot) {
            case 0 -> "（上层左侧）";
            case 1 -> "（上层中间）";
            case 2 -> "（上层右侧）";
            case 3 -> "（下层左侧）";
            case 4 -> "（下层中间）";
            case 5 -> "（下层右侧）";
            default -> "";
        };
    }

    private static String str(JsonObject o, String key) {
        return o.has(key) ? o.get(key).getAsString() : "";
    }

    private static int intOf(JsonObject o, String key) {
        return o.has(key) ? o.get(key).getAsInt() : 0;
    }

    private static JsonObject note(String msg) {
        JsonObject d = new JsonObject();
        d.addProperty("note", msg);
        return d;
    }
}
