package com.cowboymod.kcard.client;

import com.cowboymod.CowboyMod;
import com.cowboymod.kcard.KcardCatalog;
import com.cowboymod.kcard.KcardComponents;
import com.cowboymod.kcard.KcardMod;
import com.cowboymod.kcard.KcardSummonService;
import com.cowboymod.kcard.KcardVariant;
import com.cowboymod.kcard.KcardWearComponent;
import com.cowboymod.kcard.network.KcardActionC2S;
import com.cowboymod.kcard.network.KcardCabinetStateS2C;
import com.cowboymod.kcard.network.KcardSyncHoldingsS2C;
import com.cowboymod.kcard.network.KcardWearC2S;
import com.mojang.blaze3d.vertex.PoseStack;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * 传说K卡 全屏收藏界面（{@code /kcard} 打开；M5 重做：网站「高级黑」风格 + 佩戴）。
 *
 * <p>布局：顶栏（标题/计数/刷新）＋ 左网格（可滚动，真实全息缩略图）＋ 右玻璃面板
 * （人模预览 → 三位置 chips → 佩戴/取下 → 佩戴状态 → 3D 查看/召唤 → 提示）。
 *
 * <p>渲染帧序（承重墙，M4 三段序扩六段；原因：面板/格子是批次、缩略图与佩戴卡是立即绘制）：
 * <ol>
 *   <li>背景（模糊 + 近黑罩）→ 面板/顶栏/分隔线（批次）→ flush；</li>
 *   <li>scissor 网格内：格子底（批次）→ flush → 全息缩略图（立即绘制）→ 关 scissor；</li>
 *   <li>人模预览（原版数学，内部自 flush；试戴覆盖 set→render→clear）；</li>
 *   <li>widget 按钮/chips（批次）→ flush；</li>
 *   <li>scissor 网格内：格子文本/空态/滚动条（批次）→ flush → 关 scissor；</li>
 *   <li>顶栏与面板文本（批次，帧末最后落，天然盖在最上）。</li>
 * </ol>
 * 交互：左键选卡；点 chip 选佩戴位；拖拽人模旋转（yaw 自由 / pitch ±35°）；网格区滚轮滚动。
 */
public class KcardBrowseScreen extends Screen {
    // —— 色板（镜像网站「高级黑」，与 KcardUiButton 的常量成对） ——
    private static final int COL_HAIRLINE = 0x33545458;   // rgba(84,84,88,.30)
    private static final int TXT_MAIN = 0xFFF5F5F7;
    private static final int TXT_SUB = 0xFF98989D;
    private static final int TXT_DIM = 0xFF7C7C80;
    private static final int TXT_GOLD = 0xFFE8B64C;
    private static final int TXT_GOLD_LIGHT = 0xFFFFE9A8;

    // —— 布局 ——
    private static final int MARGIN = 16;
    private static final int TOP_H = 48;
    private static final int CELL_W = 104;
    private static final int CELL_H = 140;
    private static final int CELL_GAP = 12;
    /** 缩略图缩放：GUI 基准 9.6×14.4px（KcardClient.GUI_SCALE），5 → 48×72px。 */
    private static final float THUMB_SCALE = 5f;
    private static final float THUMB_CENTER_Y = 50f; // 缩略图中心在格子内的纵向位置

    private static final ResourceLocation SPRITE_PANEL = sprite("panel");
    private static final ResourceLocation SPRITE_CELL = sprite("cell");
    private static final ResourceLocation SPRITE_CELL_SEL = sprite("cell_selected");

    private final List<KcardSyncHoldingsS2C.Entry> entries = new ArrayList<>();
    private int selected = -1;
    private int wearSlot = KcardWearComponent.SLOT_WRIST;
    private double scrollOffset;
    private final KcardWearPreview preview = new KcardWearPreview();

    /** 展示柜上下文（10-06）：非 0 = 从该柜子打开（顶部显示「展示柜」页签）；0 = 普通 /kcard。 */
    private long cabinetPos;
    /** 页签：0=装备K卡（默认，原界面完全不变），1=展示柜（仅柜子上下文可选）。 */
    private int tab = 0;
    /** 展示柜页内容（S2-5：3D 柜子 + 六槽购买状态机；与界面共享 entries 引用）。 */
    private final KcardCabinetPanel cabinetPanel = new KcardCabinetPanel(entries);

    private KcardUiButton refreshButton;
    private KcardUiButton tabEquip;
    private KcardUiButton tabCabinet;
    private KcardUiButton wristChip;
    private KcardUiButton chestChip;
    private KcardUiButton armChip;
    private KcardUiButton wearButton;
    private KcardUiButton removeButton;
    private KcardUiButton viewButton;
    private KcardUiButton summonButton;

    public KcardBrowseScreen(List<KcardSyncHoldingsS2C.Entry> initial) {
        this(initial, 0L);
    }

    public KcardBrowseScreen(List<KcardSyncHoldingsS2C.Entry> initial, long pos) {
        super(Component.literal("传说K卡"));
        this.cabinetPos = pos;
        applyCabinetCache();
        updateHoldings(initial, pos);
    }

    /** 载入当前柜子的缓存快照（初开/换柜时补种；面板已有快照则不覆盖——实时更新走 onCabinetState）。 */
    private void applyCabinetCache() {
        if (cabinetPos == 0L) return;
        cabinetPanel.prepareFor(cabinetPos);
        if (!cabinetPanel.hasState()) {
            KcardCabinetStateS2C st = KcardCabinetClientCache.get(cabinetPos);
            if (st != null) cabinetPanel.setState(st);
        }
    }

    public void updateHoldings(List<KcardSyncHoldingsS2C.Entry> list) {
        updateHoldings(list, cabinetPos);
    }

    /** 收到新的网站持有列表（初次开屏 / 刷新按钮回包）。选择失效时清空选择。 */
    public void updateHoldings(List<KcardSyncHoldingsS2C.Entry> list, long pos) {
        if (pos != 0L) {
            // 带柜子的回包才更新上下文；普通刷新（pos=0）不把展示柜页踢掉
            this.cabinetPos = pos;
            applyCabinetCache();
        }
        entries.clear();
        entries.addAll(list);
        if (selected >= entries.size()) selected = -1;
        clampScroll();
        updateButtons();
    }

    /** 展示柜权威快照到达（持有回包后补发；界面原地刷新——S2-5 页签消费）。 */
    public void onCabinetState(KcardCabinetStateS2C state) {
        if (state.pos() != 0L && state.pos() != cabinetPos) {
            // state 先到（holdings 在途）或换了柜子：以快照为准先认上下文再落数据
            cabinetPos = state.pos();
            cabinetPanel.prepareFor(cabinetPos);
        }
        cabinetPanel.setCabinetPos(cabinetPos);
        cabinetPanel.setState(state);
        updateButtons();
    }

    private static ResourceLocation sprite(String name) {
        return ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "kcard/" + name);
    }

    // ---- 布局计算（init 与 render 共用，单一事实源） ----

    private int panelW() { return Mth.clamp(this.width / 3, 220, 324); }
    private int panelX() { return this.width - MARGIN - panelW(); }
    private int panelY() { return TOP_H; }
    private int panelH() { return this.height - TOP_H - MARGIN; }
    private int gridX() { return MARGIN; }
    private int gridY() { return TOP_H; }
    private int gridW() { return Math.max(72, panelX() - 2 * MARGIN); }
    private int gridH() { return this.height - TOP_H - MARGIN; }

    private int columns() { return Math.max(1, (gridW() + CELL_GAP) / (CELL_W + CELL_GAP)); }
    private int totalHeight() { return ((entries.size() + columns() - 1) / columns()) * (CELL_H + CELL_GAP); }

    private int previewX1() { return panelX() + 12; }
    private int previewX2() { return panelX() + panelW() - 12; }
    private int previewTop() { return panelY() + 12; }
    private int previewBottom() { return Math.max(previewTop() + 24, chipY() - 10); } // 极小窗口下宁可压扁也不与 chips 重叠

    private int hintY() { return panelY() + panelH() - 21; }
    private int actionY() { return panelY() + panelH() - 48; }
    private int sepY() { return actionY() - 12; }
    private int statusY() { return sepY() - 14; }
    private int wearY() { return statusY() - 26; }
    private int chipY() { return wearY() - 28; }

    private void clampScroll() {
        scrollOffset = Math.max(0, Math.min(scrollOffset, Math.max(0, totalHeight() - gridH())));
    }

    @Override
    protected void init() {
        super.init();
        int px = panelX();
        int pw = panelW();

        refreshButton = this.addRenderableWidget(new KcardUiButton(
            this.width - MARGIN - 64, (TOP_H - 22) / 2, 64, 22,
            Component.literal("刷新"), KcardUiButton.Style.NORMAL, b -> requestRefresh()));

        int chipW = (pw - 24 - 12) / 3;
        int chipY = chipY();
        wristChip = this.addRenderableWidget(new KcardUiButton(px + 12, chipY, chipW, 22,
            Component.literal("手腕"), KcardUiButton.Style.CHIP,
            b -> setWearSlot(KcardWearComponent.SLOT_WRIST)));
        chestChip = this.addRenderableWidget(new KcardUiButton(px + 12 + chipW + 6, chipY, chipW, 22,
            Component.literal("胸口"), KcardUiButton.Style.CHIP,
            b -> setWearSlot(KcardWearComponent.SLOT_CHEST)));
        armChip = this.addRenderableWidget(new KcardUiButton(px + 12 + 2 * (chipW + 6), chipY, chipW, 22,
            Component.literal("肩膀"), KcardUiButton.Style.CHIP,
            b -> setWearSlot(KcardWearComponent.SLOT_SHOULDER)));

        int halfW = (pw - 24 - 6) / 2;
        int wearY = wearY();
        wearButton = this.addRenderableWidget(new KcardUiButton(px + 12, wearY, halfW, 22,
            Component.literal("佩戴"), KcardUiButton.Style.PRIMARY, b -> wearSelected()));
        removeButton = this.addRenderableWidget(new KcardUiButton(px + 12 + halfW + 6, wearY, halfW, 22,
            Component.literal("取下"), KcardUiButton.Style.GHOST, b -> removeWear()));

        int actionY = actionY();
        viewButton = this.addRenderableWidget(new KcardUiButton(px + 12, actionY, halfW, 22,
            Component.literal("3D 查看"), KcardUiButton.Style.NORMAL, b -> viewSelected()));
        summonButton = this.addRenderableWidget(new KcardUiButton(px + 12 + halfW + 6, actionY, halfW, 22,
            Component.literal("召唤"), KcardUiButton.Style.NORMAL, b -> summonSelected()));

        // 展示柜上下文才显示的页签（无柜子时 visible=false，布局与现状完全一致）
        tabEquip = this.addRenderableWidget(new KcardUiButton(MARGIN, (TOP_H - 22) / 2, 76, 22,
            Component.literal("装备K卡"), KcardUiButton.Style.CHIP, b -> switchTab(0)));
        tabCabinet = this.addRenderableWidget(new KcardUiButton(MARGIN + 82, (TOP_H - 22) / 2, 64, 22,
            Component.literal("展示柜"), KcardUiButton.Style.CHIP, b -> switchTab(1)));
        // 展示柜页控件（天数 chips + 操作按钮；页签不可见时整组 setActive(false)）
        for (KcardUiButton b : cabinetPanel.buildWidgets(px, pw, chipY, wearY, actionY)) {
            this.addRenderableWidget(b);
        }

        updateButtons();
    }

    /** 按钮态与选中/佩戴状态同步（每帧开头也调一次，服务端组件同步进来后即时反映）。 */
    private void updateButtons() {
        boolean has = selected >= 0 && selected < entries.size();
        boolean cabinetView = cabinetPos != 0L && tab == 1;
        if (wearButton != null) {
            wearButton.active = has;
            viewButton.active = has;
            summonButton.active = has;
            KcardWearComponent c = wearComponent();
            removeButton.active = c != null && c.wearing();
            wristChip.setSelected(wearSlot == KcardWearComponent.SLOT_WRIST);
            chestChip.setSelected(wearSlot == KcardWearComponent.SLOT_CHEST);
            armChip.setSelected(wearSlot == KcardWearComponent.SLOT_SHOULDER);
        }
        // 装备页控件在展示柜页整体隐藏（visible=false 时 widget 循环不画、点击也被拦）
        boolean equipVisible = !cabinetView;
        if (wearButton != null) {
            wearButton.visible = equipVisible;
            removeButton.visible = equipVisible;
            viewButton.visible = equipVisible;
            summonButton.visible = equipVisible;
            wristChip.visible = equipVisible;
            chestChip.visible = equipVisible;
            armChip.visible = equipVisible;
        }
        if (tabEquip != null) {
            boolean showTabs = cabinetPos != 0L;
            tabEquip.visible = showTabs;
            tabCabinet.visible = showTabs;
            tabEquip.setSelected(tab == 0);
            tabCabinet.setSelected(tab == 1);
        }
        cabinetPanel.setActive(cabinetView);
        cabinetPanel.syncButtons(selected);
    }

    @Nullable
    private KcardWearComponent wearComponent() {
        if (this.minecraft == null || this.minecraft.player == null) return null;
        return KcardWearComponent.KEY.getNullable(this.minecraft.player);
    }

    // ---- 动作 ----

    private void setWearSlot(int slot) {
        this.wearSlot = slot;
        updateButtons();
    }

    /** 页签切换（0=装备K卡 / 1=展示柜）。切到展示柜时先吃缓存快照，没有则向网站查一次。 */
    private void switchTab(int t) {
        this.tab = t;
        updateButtons();
        if (t == 1 && cabinetPos != 0L && !cabinetPanel.hasState()) {
            KcardCabinetStateS2C st = KcardCabinetClientCache.get(cabinetPos);
            if (st != null) cabinetPanel.setState(st);
            else requestRefresh();
        }
    }

    /** 展示柜页的版面参数（面板区当前几何，init/render/mouseClicked 单一事实源）。 */
    private KcardCabinetPanel.View cabinetView() {
        return new KcardCabinetPanel.View(panelX(), panelW(), previewTop(), previewBottom(), statusY(), hintY());
    }

    private void requestRefresh() {
        // 10-06：带柜子位置刷新——回包才带回 pos（否则展示柜页签会被刷没；服务端校验位置合法）
        ClientPlayNetworking.send(new KcardActionC2S(KcardActionC2S.REFRESH, "", cabinetPos));
    }

    private void summonSelected() {
        if (selected < 0 || selected >= entries.size()) return;
        ClientPlayNetworking.send(new KcardActionC2S(KcardActionC2S.SUMMON, entries.get(selected).variant().key()));
    }

    private void wearSelected() {
        if (selected < 0 || selected >= entries.size()) return;
        ClientPlayNetworking.send(new KcardWearC2S(entries.get(selected).variant(), wearSlot));
    }

    private void removeWear() {
        ClientPlayNetworking.send(new KcardWearC2S(null, -1));
    }

    private void viewSelected() {
        if (selected < 0 || selected >= entries.size()) return;
        if (this.minecraft != null) {
            this.minecraft.setScreen(new KcardDisplayScreen(entries.get(selected).variant(), this));
        }
    }

    // ---- 渲染 ----

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.renderBackground(graphics, mouseX, mouseY, partialTick); // 世界模糊 + 标准暗化
        graphics.fill(0, 0, this.width, this.height, 0xE8000000);      // 近黑罩：高级黑底，留一丝环境
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        clampScroll();
        updateButtons(); // 与 CCA 同步的佩戴状态保持同步
        this.renderBackground(graphics, mouseX, mouseY, delta);

        final int px = panelX(), pw = panelW(), py = panelY(), ph = panelH();
        final int gx = gridX(), gy = gridY(), gw = gridW(), gh = gridH();
        final int columns = columns();

        // —— 1. 面板 / 顶栏 / 分隔线 / 滚动条槽 / 格子底 ——
        graphics.blitSprite(SPRITE_PANEL, px, py, pw, ph);
        graphics.fill(0, TOP_H - 1, this.width, TOP_H, COL_HAIRLINE);
        graphics.fill(px + 12, sepY(), px + pw - 12, sepY() + 1, COL_HAIRLINE);
        graphics.fill(gx + gw - 3, gy, gx + gw, gy + gh, 0x14FFFFFF);
        graphics.flush();

        graphics.enableScissor(gx, gy, gx + gw, gy + gh);
        for (int i = 0; i < entries.size(); i++) {
            int[] xy = cellOrigin(i, columns);
            if (!cellIntersects(xy[1], gh, gy)) continue;
            graphics.blitSprite(i == selected ? SPRITE_CELL_SEL : SPRITE_CELL, xy[0], xy[1], CELL_W, CELL_H);
        }
        graphics.flush();

        // —— 2. 缩略图（立即绘制，必须在格子底 flush 之后） ——
        for (int i = 0; i < entries.size(); i++) {
            int[] xy = cellOrigin(i, columns);
            if (!cellIntersects(xy[1], gh, gy)) continue;
            drawThumb(graphics, xy[0], xy[1], entries.get(i));
        }
        graphics.disableScissor();

        // —— 3. 右区内容：装备页=人模预览（试戴覆盖）；展示柜页=3D 柜子+六槽+状态（S2-5） ——
        if (cabinetPos != 0L && tab == 1) {
            cabinetPanel.render(graphics, cabinetView(), selected, mouseX, mouseY);
        } else if (this.minecraft != null && this.minecraft.player != null) {
            KcardVariant ov = (selected >= 0 && selected < entries.size())
                ? entries.get(selected).variant() : null;
            KcardWearPreview.setOverride(ov, (byte) wearSlot);
            try {
                preview.render(graphics, previewX1(), previewTop(), previewX2(), previewBottom(),
                    this.minecraft.player);
            } finally {
                KcardWearPreview.clearOverride();
            }
        }

        // —— 4. widget 层（按钮/chips；复刻 Screen.render 的 widget 循环，但避开其私有 renderables
        //      字段与自带的 renderBackground——背景本方法已画过，走 super.render 会画第二遍） ——
        for (GuiEventListener child : this.children()) {
            if (child instanceof Renderable renderable) {
                renderable.render(graphics, mouseX, mouseY, delta);
            }
        }
        graphics.flush();

        // —— 5. 网格文本 + 空态 + 滚动条（scissor 内，防滚动半行文字出界） ——
        graphics.enableScissor(gx, gy, gx + gw, gy + gh);
        for (int i = 0; i < entries.size(); i++) {
            int[] xy = cellOrigin(i, columns);
            if (!cellIntersects(xy[1], gh, gy)) continue;
            drawCellText(graphics, xy[0], xy[1], entries.get(i));
        }
        if (entries.isEmpty()) {
            String empty = "你还没有传说 K 卡";
            String empty2 = "去列车小网站抽卡吧";
            graphics.drawString(this.font, Component.literal(empty),
                gx + (gw - this.font.width(empty)) / 2, gy + gh / 2 - 14, TXT_SUB, false);
            graphics.drawString(this.font, Component.literal(empty2),
                gx + (gw - this.font.width(empty2)) / 2, gy + gh / 2, TXT_DIM, false);
        }
        drawScrollbarThumb(graphics, gx, gy, gw, gh);
        graphics.flush();
        graphics.disableScissor();

        // —— 6. 顶栏与面板文本（帧末落盘，天然盖在最上） ——
        String count = "网站账本 · 只读 · 共 " + entries.size() + " 种";
        if (cabinetPos == 0L) {
            graphics.drawString(this.font, Component.literal("传说 K 卡"), MARGIN, (TOP_H - 9) / 2, TXT_GOLD, false);
            graphics.drawString(this.font, Component.literal(count),
                MARGIN + this.font.width("传说 K 卡") + 12, (TOP_H - 9) / 2 + 1, TXT_DIM, false);
        } else {
            // 柜子上下文：标题位让给「装备K卡 | 展示柜」页签，计数右移并对刷新按钮截断
            int cx = MARGIN + 82 + 64 + 14;
            int cw = (this.width - MARGIN - 64 - 8) - cx;
            String c2 = this.font.width(count) > cw ? this.font.plainSubstrByWidth(count, cw - 8) + "…" : count;
            graphics.drawString(this.font, Component.literal(c2), cx, (TOP_H - 9) / 2 + 1, TXT_DIM, false);
        }

        if (!(cabinetPos != 0L && tab == 1)) {
            drawStatusLine(graphics);
            drawHintLine(graphics);
        }
    }

    /** 第 i 个格子的左上角（已含滚动偏移）。 */
    private int[] cellOrigin(int i, int columns) {
        int row = i / columns;
        int col = i % columns;
        return new int[]{
            gridX() + col * (CELL_W + CELL_GAP),
            gridY() + row * (CELL_H + CELL_GAP) - (int) scrollOffset,
        };
    }

    private boolean cellIntersects(int cellY, int gh, int gy) {
        return cellY + CELL_H >= gy && cellY <= gy + gh;
    }

    /**
     * 真实物品栈缩略图：renderItem 把物品画在传入槽位中心（原版契约：槽中心 = (x+8, y+8)），
     * 外层缩放 S 后卡中心 = 平移点 + (8S, 8S)——按此反推平移量把卡中心对准格子中线。
     */
    private void drawThumb(GuiGraphics graphics, int cellX, int cellY, KcardSyncHoldingsS2C.Entry e) {
        ItemStack stack = new ItemStack(KcardMod.KCARD);
        stack.set(KcardComponents.KCARD_VARIANT, e.variant());
        float centerX = cellX + CELL_W / 2f;
        float centerY = cellY + THUMB_CENTER_Y;
        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(centerX - 8f * THUMB_SCALE, centerY - 8f * THUMB_SCALE, 0f);
        pose.scale(THUMB_SCALE, THUMB_SCALE, 1f);
        graphics.renderItem(stack, 0, 0);
        pose.popPose();
    }

    private void drawCellText(GuiGraphics graphics, int cellX, int cellY, KcardSyncHoldingsS2C.Entry e) {
        KcardVariant v = e.variant();
        String title = KcardCatalog.title(v.cardId());
        if (this.font.width(title) > CELL_W - 10) {
            title = this.font.plainSubstrByWidth(title, CELL_W - 18) + "…";
        }
        graphics.drawString(this.font, Component.literal(title),
            cellX + (CELL_W - this.font.width(title)) / 2, cellY + 96, TXT_MAIN, false);
        String fx = KcardCatalog.fxLabel(v.fx());
        String sub = KcardCatalog.finishLabel(v.finish()) + " · " + KcardCatalog.backLabel(v.back())
            + (fx.isEmpty() ? "" : " · " + fx);
        if (this.font.width(sub) > CELL_W - 10) {
            sub = this.font.plainSubstrByWidth(sub, CELL_W - 18) + "…";
        }
        graphics.drawString(this.font, Component.literal(sub),
            cellX + (CELL_W - this.font.width(sub)) / 2, cellY + 108, TXT_DIM, false);
        if (e.count() > 1) {
            String c = "×" + e.count();
            graphics.drawString(this.font, Component.literal(c),
                cellX + CELL_W - this.font.width(c) - 6, cellY + 6, TXT_GOLD_LIGHT, false);
        }
    }

    private void drawScrollbarThumb(GuiGraphics graphics, int gx, int gy, int gw, int gh) {
        int total = totalHeight();
        if (total <= gh) return;
        int trackX = gx + gw - 3;
        int thumbH = Math.max(16, gh * gh / total);
        int thumbY = gy + (int) ((gh - thumbH) * (scrollOffset / (total - gh)));
        graphics.fill(trackX, thumbY, trackX + 3, thumbY + thumbH, 0x66F5F5F7);
    }

    private void drawStatusLine(GuiGraphics graphics) {
        KcardWearComponent c = wearComponent();
        String status;
        int color;
        if (c != null && c.wearing()) {
            KcardVariant v = c.variant();
            String fx = KcardCatalog.fxLabel(v.fx());
            status = "当前佩戴：" + KcardCatalog.title(v.cardId())
                + " · " + KcardCatalog.finishLabel(v.finish()) + " · " + KcardCatalog.backLabel(v.back())
                + (fx.isEmpty() ? "" : " · " + fx)
                + "｜" + KcardSummonService.slotLabel(c.slot());
            color = TXT_GOLD_LIGHT;
        } else {
            status = "当前佩戴：未佩戴";
            color = TXT_DIM;
        }
        if (this.font.width(status) > panelW() - 24) {
            status = this.font.plainSubstrByWidth(status, panelW() - 32) + "…";
        }
        graphics.drawString(this.font, Component.literal(status), panelX() + 12, statusY(), color, false);
    }

    private void drawHintLine(GuiGraphics graphics) {
        String hint;
        if (selected >= 0 && selected < entries.size()) {
            KcardSyncHoldingsS2C.Entry e = entries.get(selected);
            KcardVariant v = e.variant();
            hint = "选中：" + KcardCatalog.title(v.cardId())
                + (e.count() > 1 ? " ×" + e.count() : "");
        } else {
            hint = "左键选择卡片 · 拖拽右侧人模旋转";
        }
        if (this.font.width(hint) > panelW() - 24) {
            hint = this.font.plainSubstrByWidth(hint, panelW() - 32) + "…";
        }
        graphics.drawString(this.font, Component.literal(hint), panelX() + 12, hintY(), TXT_DIM, false);
    }

    // ---- 交互 ----

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (super.mouseClicked(mouseX, mouseY, button)) return true; // 按钮/chips 优先
        if (button != 0) return false;
        boolean cabinetView = cabinetPos != 0L && tab == 1;
        if (cabinetView && cabinetPanel.mouseClicked(cabinetView(), mouseX, mouseY, button, selected)) {
            return true;
        }
        if (!cabinetView && mouseX >= previewX1() && mouseX <= previewX2()
            && mouseY >= previewTop() && mouseY <= previewBottom()) {
            preview.beginDrag(mouseX, mouseY);
            return true;
        }
        int gx = gridX(), gy = gridY(), gw = gridW(), gh = gridH();
        if (mouseX < gx || mouseX > gx + gw || mouseY < gy || mouseY > gy + gh) return false;
        int columns = columns();
        for (int i = 0; i < entries.size(); i++) {
            int[] xy = cellOrigin(i, columns);
            if (mouseX >= xy[0] && mouseX <= xy[0] + CELL_W && mouseY >= xy[1] && mouseY <= xy[1] + CELL_H) {
                selected = i;
                updateButtons();
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (preview.isDragging()) {
            preview.drag(mouseX, mouseY);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (preview.isDragging()) {
            preview.endDrag();
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (mouseX >= gridX() && mouseX <= gridX() + gridW()
            && mouseY >= gridY() && mouseY <= gridY() + gridH()) {
            if (totalHeight() > gridH()) {
                scrollOffset -= scrollY * 20;
                clampScroll();
                return true;
            }
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
