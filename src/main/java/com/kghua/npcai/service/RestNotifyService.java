package com.kghua.npcai.service;

import com.google.gson.JsonObject;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * 休息区游戏内通知：chat.notify。
 * - mode=player：只发指定玩家（邀请）；mode=broadcast：全员广播（招募）。
 * - OPEN_URL 链接由本服务自建（不接收外部 url，防钓鱼/协议注入），域名固定 www.kgpaly.cloud。
 * - 点击后 MC 客户端会弹"是否打开链接"确认框（原版行为，用户已接受）。
 * - text 单行 ≤200 字，与 ChatInHandler 同样的防注入清洗。
 */
public final class RestNotifyService {

    public static final String SITE_BASE = "https://www.kgpaly.cloud/train/rest";
    private static final java.util.regex.Pattern ROOM_RE = java.util.regex.Pattern.compile("^[1-8]$");
    // 大富翁房号：dm + 4 位数字（网站 rest/daming.js genRoomId 生成，1~12 字符与 mine-monopoly 一致）
    private static final java.util.regex.Pattern DAMING_ROOM_RE =
        java.util.regex.Pattern.compile("^dm[0-9]{4}$");

    private RestNotifyService() {}

    /**
     * @param args {mode, gameId?, text, game?, room?}
     */
    public static JsonObject notify(MinecraftServer server, JsonObject args) throws WebException {
        String mode = args.has("mode") ? args.get("mode").getAsString() : "";
        if (!"player".equals(mode) && !"broadcast".equals(mode)) {
            throw new WebException("E_VALIDATION", "mode 需为 player 或 broadcast");
        }
        String text = args.has("text") ? args.get("text").getAsString().replaceAll("[\\r\\n]", " ").trim() : "";
        if (text.isEmpty()) {
            throw new WebException("E_VALIDATION", "通知内容不能为空");
        }
        if (text.length() > 200) {
            throw new WebException("E_VALIDATION", "通知不能超过 200 字");
        }

        // 可选跳转参数：game 白名单 + room 格式校验（URL 由本服务拼装，不接受外部 url）
        String game = args.has("game") ? args.get("game").getAsString() : "";
        String room = args.has("room") ? args.get("room").getAsString() : "";
        if (!game.isEmpty() && !"doudizhu".equals(game) && !"daming".equals(game)) {
            throw new WebException("E_VALIDATION", "未知的游戏");
        }
        if (!room.isEmpty()) {
            boolean ok = "doudizhu".equals(game) ? ROOM_RE.matcher(room).matches()
                : "daming".equals(game) && DAMING_ROOM_RE.matcher(room).matches();
            if (!ok) throw new WebException("E_VALIDATION", "房间号格式无效");
        }
        if (game.isEmpty() && !room.isEmpty()) {
            throw new WebException("E_VALIDATION", "room 需配合 game");
        }

        final String url;
        if (!game.isEmpty()) {
            StringBuilder sb = new StringBuilder(SITE_BASE).append("?game=").append(game);
            if (!room.isEmpty()) sb.append("&room=").append(room);
            sb.append("&join=1");
            url = sb.toString();
        } else {
            url = null;
        }

        MutableComponent msg = Component.literal(text).withStyle(ChatFormatting.GOLD)
            .withStyle(ChatFormatting.UNDERLINE);
        if (url != null) {
            msg = msg.withStyle(style -> style.withClickEvent(
                new ClickEvent(ClickEvent.Action.OPEN_URL, url)));
        }

        if ("broadcast".equals(mode)) {
            server.getPlayerList().broadcastSystemMessage(msg, false);
            JsonObject r = new JsonObject();
            r.addProperty("sent", true);
            r.addProperty("online", true);
            return r;
        }

        String gameId = args.has("gameId") ? args.get("gameId").getAsString() : "";
        if (gameId.isEmpty()) {
            throw new WebException("E_VALIDATION", "player 模式缺少 gameId");
        }
        ServerPlayer player = server.getPlayerList().getPlayerByName(gameId);
        JsonObject r = new JsonObject();
        r.addProperty("sent", true);
        r.addProperty("online", false);
        if (player != null) {
            player.sendSystemMessage(msg);
            r.addProperty("online", true);
        }
        return r;
    }
}
