package com.kghua.npcai.data;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.UUID;

/**
 * 被小脑补偿离线排队条目：玩家不在线时挂起，上线 JOIN 时自动补发（复用既有"离线计入待领，上线补发"模式）。
 */
public class CompensationPending {
    public UUID uuid;
    public String playerName;
    public int beCount;
    /** 四卡张数（杀手/平民/独赢中立/杀手中立），随发送时刻快照，防补偿内容后续修改影响已排队邮件 */
    public int[] cards = new int[4];
    public int lottery;

    public CompensationPending() {}

    public CompensationPending(UUID uuid, String playerName, int beCount, int[] cards, int lottery) {
        this.uuid = uuid;
        this.playerName = playerName;
        this.beCount = beCount;
        if (cards != null) {
            System.arraycopy(cards, 0, this.cards, 0, Math.min(4, cards.length));
        }
        this.lottery = lottery;
    }

    public JsonObject toJson() {
        JsonObject obj = new JsonObject();
        obj.addProperty("uuid", uuid.toString());
        obj.addProperty("playerName", playerName);
        obj.addProperty("beCount", beCount);
        JsonArray arr = new JsonArray();
        for (int c : cards) arr.add(c);
        obj.add("cards", arr);
        obj.addProperty("lottery", lottery);
        return obj;
    }

    public static CompensationPending fromJson(JsonObject obj) {
        CompensationPending p = new CompensationPending();
        p.uuid = UUID.fromString(obj.get("uuid").getAsString());
        p.playerName = obj.has("playerName") ? obj.get("playerName").getAsString() : "";
        p.beCount = obj.has("beCount") ? obj.get("beCount").getAsInt() : 0;
        if (obj.has("cards")) {
            JsonArray arr = obj.getAsJsonArray("cards");
            for (int i = 0; i < Math.min(4, arr.size()); i++) {
                p.cards[i] = arr.get(i).getAsInt();
            }
        }
        p.lottery = obj.has("lottery") ? obj.get("lottery").getAsInt() : 0;
        return p;
    }
}
