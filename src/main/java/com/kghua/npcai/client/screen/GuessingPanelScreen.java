package com.kghua.npcai.client.screen;

import com.kghua.npcai.network.GuessingBetPacket;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * 列车竞猜「快捷竞猜」面板（09-09 需求 5，/playnpc Guessing 触发）。
 * 半透明面板：标题「快捷竞猜」+ 花费/剩余K币 + 三选项（好人获胜/中立获胜/杀手获胜）+ 倒计时提示。
 * - 点选项 → C2S GuessingBetPacket{pick, amount} → 服务端上行网站 predict.bet 扣款，随即关面板；
 *   结果经 predict.betAck 下行到聊天栏反馈（PredictHandler → sendSystemMessage），成功/失败都会显示。
 * - esc / 倒计时结束（10s）/ 点击其他区域不会触发关闭之外的动作；超时关闭不扣K币（扣款只在点选项后发生）。
 * - 余额不足（balance < amount，含无网站账号的 balance=0）→ 三按钮禁用并提示先到列车网站。
 */
public class GuessingPanelScreen extends Screen {

    private static final int PANEL_W = 252;
    private static final int PANEL_H = 112;

    private final int amount;      // 本注金额（/playnpc Guessing 指定，10~50）
    private final int balance;     // 面板打开时网站余额快照
    private final long deadlineMs; // 倒计时截止（当前时间 + expireMs）

    private int px;
    private int py;
    private boolean settled; // 防重复下注（点过一次后忽略）

    public GuessingPanelScreen(int amount, int balance, int expireMs) {
        super(Component.literal("快捷竞猜"));
        this.amount = amount;
        this.balance = balance;
        this.deadlineMs = System.currentTimeMillis() + Math.max(1_000, expireMs);
    }

    @Override
    protected void init() {
        super.init();
        this.px = (this.width - PANEL_W) / 2;
        this.py = (this.height - PANEL_H) / 2 + 8;
        boolean canBet = this.balance >= this.amount;
        int btnW = 72;
        int gap = (PANEL_W - 24 - btnW * 3) / 2;
        int btnY = this.py + 48;
        String[] picks = {"good", "neutral", "killer"};
        String[] labels = {"好人获胜", "中立获胜", "杀手获胜"};
        for (int i = 0; i < 3; i++) {
            final String pick = picks[i];
            NoShadowButton btn = new NoShadowButton(this.px + 12 + i * (btnW + gap), btnY, btnW, 20,
                Component.literal(labels[i]), b -> placeBet(pick));
            btn.active = canBet;
            this.addRenderableWidget(btn);
        }
    }

    /** 点选项：发 C2S 下注包后关面板（网站扣款与反馈经 predict.betAck 走聊天栏） */
    private void placeBet(String pick) {
        if (this.settled) return;
        this.settled = true;
        ClientPlayNetworking.send(new GuessingBetPacket(pick, this.amount));
        this.onClose();
    }

    @Override
    public void tick() {
        super.tick();
        if (System.currentTimeMillis() >= this.deadlineMs) {
            this.onClose(); // 超时：不扣K币，静默关闭（网站若已受理，betAck 会到聊天栏）
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        // 不画全屏背景：保持游戏可见（半透明悬浮面板）
        TrainStyleRenderHelper.renderPanel(graphics, this.px, this.py, PANEL_W, PANEL_H);

        int cx = this.px + PANEL_W / 2;
        // 标题（金色，居中）
        String title = "快捷竞猜";
        graphics.drawString(this.font, Component.literal(title), cx - this.font.width(title) / 2,
            this.py + 12, 0xFFFFCC00, false);
        // 花费/剩余
        String info = "花费 " + this.amount + " K币 · 剩余 " + this.balance + " K币";
        graphics.drawString(this.font, Component.literal(info), cx - this.font.width(info) / 2,
            this.py + 30, 0xFFFFFFFF, false);

        // 底部提示（余额不足时橙色提示，否则灰色倒计时）
        String hint;
        if (this.balance < this.amount) {
            hint = "K币不足，无法下注" + (this.balance <= 0 ? "（请先到列车网站确认账号）" : "");
        } else {
            long remainSec = Math.max(0, (this.deadlineMs - System.currentTimeMillis() + 999) / 1000);
            hint = "esc 或 " + remainSec + "s 后自动关闭，不扣K币";
        }
        graphics.drawString(this.font, Component.literal(hint), cx - this.font.width(hint) / 2,
            this.py + 82, this.balance < this.amount ? 0xFFFFAA55 : 0xFFAAAAAA, false);

        super.render(graphics, mouseX, mouseY, delta);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
