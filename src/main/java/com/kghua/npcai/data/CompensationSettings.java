package com.kghua.npcai.data;

import com.google.gson.JsonObject;

/**
 * 被小脑补偿设置：四种身份卡张数 + 抽奖次数（补偿内容，全局一份）。
 * 补偿对象 = 小脑榜记录中的被小脑玩家（管理端表单自动列出，最多 30 人）。
 * 发放方式：邮箱投递，标题"被小脑补偿！"，内容"由于您被小脑&lt;次数&gt;次，特此补偿以下奖励。领取期限为永久。"
 * （expiresAt=0 永久有效；抽奖次数与投稿奖励一致，抽奖系统已断开时忽略）。
 */
public class CompensationSettings {
    private int killerCards = 0;
    private int civilianCards = 0;
    private int neutralCards = 0;
    private int neutralForKillerCards = 0;
    private int lottery = 0;
    /** 自动发放阈值（被脑次数）：当日被脑达阈值自动发一次补偿邮箱（被脑榜每日清空重计，每天最多一次）；0 = 关闭自动发放 */
    private int autoThreshold = 0;

    public int getKillerCards() {
        return killerCards;
    }

    public void setKillerCards(int killerCards) {
        this.killerCards = Math.max(0, killerCards);
    }

    public int getCivilianCards() {
        return civilianCards;
    }

    public void setCivilianCards(int civilianCards) {
        this.civilianCards = Math.max(0, civilianCards);
    }

    public int getNeutralCards() {
        return neutralCards;
    }

    public void setNeutralCards(int neutralCards) {
        this.neutralCards = Math.max(0, neutralCards);
    }

    public int getNeutralForKillerCards() {
        return neutralForKillerCards;
    }

    public void setNeutralForKillerCards(int neutralForKillerCards) {
        this.neutralForKillerCards = Math.max(0, neutralForKillerCards);
    }

    public int getLottery() {
        return lottery;
    }

    public void setLottery(int lottery) {
        this.lottery = Math.max(0, lottery);
    }

    public int getAutoThreshold() {
        return autoThreshold;
    }

    public void setAutoThreshold(int autoThreshold) {
        this.autoThreshold = Math.max(0, autoThreshold);
    }

    /** 补偿内容是否为空（全 0 = 未设置，拒绝发送） */
    public boolean isEmpty() {
        return killerCards + civilianCards + neutralCards + neutralForKillerCards + lottery <= 0;
    }

    /** 四卡数组（顺序与 MailBridge 一致：杀手/平民/独赢中立/杀手中立） */
    public int[] toCardsArray() {
        return new int[]{killerCards, civilianCards, neutralCards, neutralForKillerCards};
    }

    public JsonObject toJson() {
        JsonObject obj = new JsonObject();
        obj.addProperty("killerCards", killerCards);
        obj.addProperty("civilianCards", civilianCards);
        obj.addProperty("neutralCards", neutralCards);
        obj.addProperty("neutralForKillerCards", neutralForKillerCards);
        obj.addProperty("lottery", lottery);
        obj.addProperty("autoThreshold", autoThreshold);
        return obj;
    }

    public static CompensationSettings fromJson(JsonObject obj) {
        CompensationSettings s = new CompensationSettings();
        s.killerCards = obj.has("killerCards") ? Math.max(0, obj.get("killerCards").getAsInt()) : 0;
        s.civilianCards = obj.has("civilianCards") ? Math.max(0, obj.get("civilianCards").getAsInt()) : 0;
        s.neutralCards = obj.has("neutralCards") ? Math.max(0, obj.get("neutralCards").getAsInt()) : 0;
        s.neutralForKillerCards = obj.has("neutralForKillerCards") ? Math.max(0, obj.get("neutralForKillerCards").getAsInt()) : 0;
        s.lottery = obj.has("lottery") ? Math.max(0, obj.get("lottery").getAsInt()) : 0;
        s.autoThreshold = obj.has("autoThreshold") ? Math.max(0, obj.get("autoThreshold").getAsInt()) : 0;
        return s;
    }
}
