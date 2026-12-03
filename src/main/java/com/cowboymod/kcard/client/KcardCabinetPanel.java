package com.cowboymod.kcard.client;

import com.cowboymod.kcard.KcardCatalog;
import com.cowboymod.kcard.KcardComponents;
import com.cowboymod.kcard.KcardMod;
import com.cowboymod.kcard.KcardVariant;
import com.cowboymod.kcard.network.KcardCabinetActionC2S;
import com.cowboymod.kcard.network.KcardCabinetStateS2C;
import com.cowboymod.kcard.network.KcardSyncHoldingsS2C;
import com.kghua.npcai.client.renderer.KcardCabinetSlotDraw;
import com.kghua.npcai.data.KcardCabinetData;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

/**
 * K卡浏览界面「展示柜」页签内容（10-06 展示柜重置；11-11 改为免费 24 小时展示 + 12 小时冷却）。
 *
 * <p>仅当界面带柜子上下文（{@code cabinetPos ≠ 0}，右键柜子打开）时由 KcardBrowseScreen 挂载；
 * 装备页完全不经过本类。左侧传奇卡列表仍由浏览界面负责（选中卡 = entries[selected]），
 * 本类只画右面板 + 放卡/取下状态机：
 *
 * <ul>
 *   <li><b>渲染</b>：3D 优先——{@link KcardCabinetData} 烘焙模型 + {@link KcardCabinetSlotDraw}
 *       动态卡片/金色铭牌（结构与世界 BER 一致：卡片插在玻璃组之前）；姿态链照
 *       KcardDisplayScreen 先例（gui.flush → setShaderLights → 缩放 + y 反射 → 居中），
 *       死正视角（yaw=0）——槽位热区即投影矩形，简单可靠。模型缺失/绘制异常 → 2D 回退
 *       （2×3 格 + 物品缩略图），状态机不变；</li>
 *   <li><b>六槽热区</b>：由锚点投影计算（含铭牌区域），渲染与点击共用一份矩形；</li>
 *   <li><b>免费放置（11-11）</b>：点空槽选中 → 左侧选卡 → 「放卡」；首次放卡从此刻起展示
 *       <b>24 小时</b>，期间可随意换卡（不重置计时）；任何时刻「取下」都会立刻空出槽位并
 *       立刻进入 <b>12 小时</b>放置冷却；每人同一时间只能有一个展示位。全程 0 K币；</li>
 *   <li><b>剩余时间</b>：每个槽位顶部显示「剩余 XhYm」，空槽在冷却期显示「冷却中」；</li>
 *   <li><b>E_TIMEOUT 哲学</b>：发送后锁按钮，等服务端 state 落定；超时只提示「重开柜子确认」，
 *       绝不本地判失败重发（服务端是权威）。</li>
 * </ul>
 */
public final class KcardCabinetPanel {

    /** 页签布局切面（由 KcardBrowseScreen 每帧给出；渲染与点击热区共用同一组数值）。 */
    public record View(int px, int pw, int previewTop, int previewBottom, int statusY, int hintY) {}

    private static final int SLOTS = KcardCabinetStateS2C.SLOTS;

    /** 槽位序与烘焙锚点/网站价表一致：0/1/2=上层左中右，3/4/5=下层左中右。 */
    private static final String[] SLOT_NAMES =
        {"上层左侧", "上层中间", "上层右侧", "下层左侧", "下层中间", "下层右侧"};

    /** 等待服务端回执上限（超时只提示重开柜子，不本地判失败）。 */
    private static final long SEND_TIMEOUT_MS = 10_000L;
    private static final long FLASH_MS = 3_500L;

    // 色板与 KcardBrowseScreen/KcardUiButton 成对（改一起改）
    private static final int TXT_SUB = 0xFF98989D;
    private static final int TXT_DIM = 0xFF7C7C80;
    private static final int TXT_GOLD = 0xFFFFD75E;
    private static final int TXT_GOLD_LIGHT = 0xFFFFE9A8;
    private static final int TXT_RED = 0xFFFF7B72;

    private static final int BORDER_EMPTY = 0x38FFFFFF;
    private static final int BORDER_EMPTY_HOVER = 0x88FFFFFF;
    private static final int BORDER_MINE = 0xCCE8B64C;
    private static final int BORDER_OTHER = 0x22FFFFFF;

    // 展示柜 3D 光照：与 KcardDisplayScreen 同款（偏正面主光 + 正上方补光）——不继承 HUD 遗留方向对
    private static final Vector3f LIGHT_0 = new Vector3f(0f, -0.33f, 1f).normalize();
    private static final Vector3f LIGHT_1 = new Vector3f(0f, -1f, 0f);

    /** 与浏览界面同一份持有列表（引用共享；界面清空/重填不动本引用）。 */
    private final List<KcardSyncHoldingsS2C.Entry> entries;

    private long cabinetPos;
    @Nullable
    private KcardCabinetStateS2C state;

    // —— 放卡状态机 ——
    /** 最近点选的槽（信息展示/放卡/取下目标；-1 = 无）。 */
    private int selectedSlot = -1;
    /** 最近一次同步进来的左侧选中下标（按钮可用性判定用）。 */
    private int lastSel = -1;
    private int sendingKind;              // 0=空闲 2=等待放卡/取下回执
    private long sendingSince;

    private String flashText = "";
    private int flashColor = TXT_SUB;
    private long flashUntil;

    /** 3D 渲染熔断：绘制异常一次即本界面回退 2D（照 KcardClient.reportRenderFailure 哲学）。 */
    private boolean use3D = true;

    @Nullable
    private KcardUiButton placeButton;
    @Nullable
    private KcardUiButton removeButton;

    // —— 槽位屏幕矩形（layout 每帧/每次点击前计算；3D=锚点投影，2D=网格） ——
    private final int[][] slotRects = new int[SLOTS][4];
    private final boolean[] rectValid = new boolean[SLOTS];
    private float projScale = 1f;
    private float projCx;
    private float projCy;
    private float projMidY;

    public KcardCabinetPanel(List<KcardSyncHoldingsS2C.Entry> entries) {
        this.entries = entries;
    }

    // ---- 数据接入（浏览界面转发） ----

    /** 切到某柜子（初开/换柜）：清本地流程态，等权威快照。同柜子重复调用是 no-op（不打断本地流程）。 */
    public void prepareFor(long pos) {
        if (this.cabinetPos == pos) return;
        this.cabinetPos = pos;
        this.state = null;
        this.selectedSlot = -1;
        this.sendingKind = 0;
        this.flashText = "";
        this.flashUntil = 0L;
    }

    public void setCabinetPos(long pos) {
        this.cabinetPos = pos;
    }

    /** 是否已有当前柜子的权威快照（界面用它决定是否从缓存补种 / 发起刷新）。 */
    public boolean hasState() {
        return state != null;
    }

    /** 服务端快照到达：落定在途事务（11-11 起槽位/冷却都由服务端算好，界面不再做租用链）。 */
    public void setState(KcardCabinetStateS2C s) {
        this.state = s;
        if (s.pos() != 0L) this.cabinetPos = s.pos();
        if (sendingKind != 0) {
            sendingKind = 0;
        }
    }

    /** 页签激活开关（本类所有 widget 的可见性；装备页时全部隐藏）。 */
    public void setActive(boolean active) {
        if (placeButton != null) placeButton.visible = active;
        if (removeButton != null) removeButton.visible = active;
    }

    /** 由浏览界面 init() 调用：创建（重建）本页控件并返回，界面负责 addRenderableWidget。 */
    public List<KcardUiButton> buildWidgets(int px, int pw, int chipY, int wearY, int actionY) {
        List<KcardUiButton> out = new ArrayList<>(2);
        int halfW = (pw - 24 - 6) / 2;
        placeButton = new KcardUiButton(px + 12, actionY, halfW, 22,
            Component.literal("放卡"), KcardUiButton.Style.NORMAL, b -> placeCard());
        removeButton = new KcardUiButton(px + 12 + halfW + 6, actionY, halfW, 22,
            Component.literal("取下"), KcardUiButton.Style.GHOST, b -> removeCard());
        out.add(placeButton);
        out.add(removeButton);
        return out;
    }

    /** 按钮可用性/选中态（浏览界面每帧 updateButtons 时调用；lastSel = 左侧选中下标）。 */
    public void syncButtons(int selectedCard) {
        this.lastSel = selectedCard;
        long now = System.currentTimeMillis();
        boolean busy = sendingKind != 0;
        KcardCabinetStateS2C.CabinetSlot s = selectedSlot >= 0 ? slotAt(selectedSlot, now) : null;
        KcardVariant v = selectedVariant(selectedCard);

        if (placeButton != null) {
            boolean usable;
            if (s != null && isMine(s)) {
                // 自己的展示位：展示期间可随意换卡（不重置计时），同卡不必重复发送
                usable = v != null && (s.cardId().isEmpty() || !sameVariant(s, v));
            } else {
                // 空位：必须没有进行中的展示、且不在 12 小时冷却内
                usable = v != null && canStartDisplay(now);
            }
            placeButton.active = !busy && usable;
        }
        if (removeButton != null) {
            removeButton.active = !busy && s != null && isMine(s) && !s.cardId().isEmpty();
        }
    }

    // ---- 渲染 ----

    public void render(GuiGraphics gui, View v, int selectedCard, int mouseX, int mouseY) {
        checkSendTimeout();
        syncButtons(selectedCard);
        layout(v);
        long now = System.currentTimeMillis();
        Font font = Minecraft.getInstance().font;

        KcardCabinetData.Model model = KcardCabinetData.get();
        boolean can3D = use3D && !model.isEmpty() && model.slots().length >= SLOTS;
        if (can3D) {
            drawCabinet3D(gui, now);
        } else {
            drawFallback2D(gui);
        }
        drawSlotOverlays(gui, font, now, mouseX, mouseY, can3D);
        drawStatus(gui, v, font, now);
        drawHint(gui, v, font, selectedCard, now);
    }

    /** 六槽热区计算：3D=按锚点正投影（死正视角，模型局部 x/y 线性映射），2D=2×3 网格。 */
    private void layout(View v) {
        KcardCabinetData.Model model = KcardCabinetData.get();
        boolean can3D = use3D && !model.isEmpty() && model.slots().length >= SLOTS;
        if (can3D) {
            float[] b = model.bounds();
            float midY = (b[1] + b[4]) / 2f;
            float modelH = Math.max(0.5f, b[4] - b[1]);
            int regionH = Math.max(40, v.previewBottom() - v.previewTop());
            float s = Math.min((regionH - 10f) / modelH, (v.pw() - 40f) / 1.15f);
            float cx = v.px() + v.pw() / 2f;
            float cy = (v.previewTop() + v.previewBottom()) / 2f;
            projScale = s;
            projCx = cx;
            projCy = cy;
            projMidY = midY;
            KcardCabinetData.Anchor[] slots = model.slots();
            KcardCabinetData.Anchor[] plates = model.plates();
            for (int i = 0; i < SLOTS; i++) {
                KcardCabinetData.Anchor a = slots[i];
                float sx = cx + a.cx * s;
                float sy = cy - (a.cy - midY) * s;
                float bottom = sy + a.h / 2f * s + 3f;
                if (i < plates.length) {
                    // 铭牌并进点击区：点金色名片也能选中该槽
                    bottom = Math.max(bottom,
                        cy - (plates[i].cy - midY) * s + plates[i].h / 2f * s + 2f);
                }
                slotRects[i][0] = Math.round(sx - a.w / 2f * s - 3f);
                slotRects[i][1] = Math.round(sy - a.h / 2f * s - 3f);
                slotRects[i][2] = Math.round(sx + a.w / 2f * s + 3f);
                slotRects[i][3] = Math.round(bottom);
                rectValid[i] = true;
            }
        } else {
            int regionH = Math.max(60, v.previewBottom() - v.previewTop());
            int cellW = Math.min((v.pw() - 24 - 12) / 3, 84);
            int cellH = Math.min((regionH - 10) / 2, 116);
            int gw = cellW * 3 + 12;
            int x0 = v.px() + (v.pw() - gw) / 2;
            int y0 = v.previewTop() + (regionH - (cellH * 2 + 6)) / 2;
            for (int i = 0; i < SLOTS; i++) {
                int col = i % 3;
                int row = i / 3;
                slotRects[i][0] = x0 + col * (cellW + 6);
                slotRects[i][1] = y0 + row * (cellH + 6);
                slotRects[i][2] = slotRects[i][0] + cellW;
                slotRects[i][3] = slotRects[i][1] + cellH;
                rectValid[i] = true;
            }
        }
    }

    /**
     * 3D 柜体 + 动态卡片/铭牌（结构 = 世界 BER 的 GUI 版）：gui.flush 落 GUI 批次 →
     * 显式光方向 → 居中缩放 + y 反射（模型 +y 向上）→ 组序绘制（卡片插在玻璃之前）→ endBatch。
     * 深度由硬件负责自遮挡（GameRenderer 已清深度缓冲；GUI 批次自身不测深度，字节码实证）。
     */
    private void drawCabinet3D(GuiGraphics gui, long now) {
        KcardCabinetData.Model model = KcardCabinetData.get();
        gui.flush();
        RenderSystem.setShaderLights(LIGHT_0, LIGHT_1);
        PoseStack pose = gui.pose();
        pose.pushPose();
        try {
            pose.translate(projCx, projCy, 100f);
            pose.scale(projScale, -projScale, projScale);   // y 反射：模型 +y 向上
            pose.translate(0f, -projMidY, 0f);              // 模型中心（x/z 已居中）归零
            MultiBufferSource.BufferSource buffers = gui.bufferSource();
            boolean slotsDrawn = false;
            for (KcardCabinetData.Group group : model.groups()) {
                if (group.translucent() && !slotsDrawn) {
                    drawSlots(pose, buffers, now);          // 卡片先、玻璃后
                    slotsDrawn = true;
                }
                RenderType type = group.translucent()
                    ? RenderType.entityTranslucent(group.texture())
                    : RenderType.entityCutoutNoCull(group.texture());
                VertexConsumer vc = buffers.getBuffer(type);
                PoseStack.Pose entry = pose.last();
                for (KcardCabinetData.Poly p : group.quads()) {
                    for (int i = 0; i < 4; i++) {
                        vc.addVertex(entry, p.pos[i * 3], p.pos[i * 3 + 1], p.pos[i * 3 + 2])
                            .setColor(group.r(), group.g(), group.b(), group.a())
                            .setUv(p.uv[i * 2], p.uv[i * 2 + 1])
                            .setOverlay(OverlayTexture.NO_OVERLAY)
                            .setLight(LightTexture.FULL_BRIGHT)  // 界面内常亮（展示语境）
                            .setNormal(entry, p.nx, p.ny, p.nz);
                    }
                }
            }
            if (!slotsDrawn) drawSlots(pose, buffers, now);
            buffers.endBatch();
        } catch (Throwable t) {
            use3D = false;                     // 本界面回退 2D（状态机不变）
            KcardClient.reportRenderFailure(t);
        } finally {
            pose.popPose();
        }
    }

    /** 六槽动态内容（同世界 BER：空位/过期不画；卡片 + 金色铭牌）。无权威快照 = 空柜。 */
    private void drawSlots(PoseStack pose, MultiBufferSource.BufferSource buffers, long now) {
        if (state == null) return;
        KcardCabinetData.Model model = KcardCabinetData.get();
        KcardCabinetData.Anchor[] slots = model.slots();
        KcardCabinetData.Anchor[] plates = model.plates();
        int n = Math.min(slots.length, SLOTS);
        for (int i = 0; i < n; i++) {
            KcardCabinetStateS2C.CabinetSlot s = state.slots()[i];
            if (s == null || now >= s.expiresAt()) continue;
            KcardCabinetSlotDraw.drawSlot(pose, buffers, slots[i], s.cardId(), s.finish(), s.back(), s.fx(), false);
            if (i < plates.length) {
                KcardCabinetSlotDraw.drawPlate(pose, buffers, plates[i], s.owner());
            }
        }
    }

    /** 2D 回退：格子底 + 物品缩略图（边框/文案由 drawSlotOverlays 统一画）。 */
    private void drawFallback2D(GuiGraphics gui) {
        long now = System.currentTimeMillis();
        for (int i = 0; i < SLOTS; i++) {
            if (!rectValid[i]) continue;
            int[] r = slotRects[i];
            gui.fill(r[0], r[1], r[2], r[3], 0x66101014);
            KcardCabinetStateS2C.CabinetSlot s = slotAt(i, now);
            if (s != null && !s.cardId().isEmpty()) {
                ItemStack stack = new ItemStack(KcardMod.KCARD);
                stack.set(KcardComponents.KCARD_VARIANT,
                    new KcardVariant(s.cardId(), s.finish(), s.back(), s.fx()));
                float scale = Math.max(1f, (r[3] - r[1] - 26) / 14.4f);
                float cx = (r[0] + r[2]) / 2f;
                float cy = r[1] + (r[3] - r[1]) * 0.42f;
                PoseStack pose = gui.pose();
                pose.pushPose();
                pose.translate(cx - 8f * scale, cy - 8f * scale, 0f);
                pose.scale(scale, scale, 1f);
                gui.renderItem(stack, 0, 0);
                pose.popPose();
            }
        }
    }

    /** 槽位边框 + 剩余时间/状态/持有者（3D 的持有者名由柜内金色铭牌承担）。 */
    private void drawSlotOverlays(GuiGraphics gui, Font font, long now,
                                  int mouseX, int mouseY, boolean is3D) {
        for (int i = 0; i < SLOTS; i++) {
            if (!rectValid[i]) continue;
            int[] r = slotRects[i];
            KcardCabinetStateS2C.CabinetSlot s = slotAt(i, now);
            boolean hover = mouseX >= r[0] && mouseX <= r[2] && mouseY >= r[1] && mouseY <= r[3];
            int border;
            int thickness = 1;
            if (s == null) {
                border = hover ? BORDER_EMPTY_HOVER : BORDER_EMPTY;
            } else if (isMine(s)) {
                border = BORDER_MINE;
                thickness = 2;
            } else {
                border = BORDER_OTHER;
            }
            outline(gui, r, border, thickness);

            if (s == null) {
                // 空位：冷却中明确显示；否则提示可放置（免费）
                long cd = cooldownRemaining(now);
                String txt = cd > 0 ? "冷却中 " + remainTime(cd) : "空闲";
                centered(gui, font, txt, r, cd > 0 ? TXT_RED : TXT_SUB);
            } else if (isMine(s)) {
                String rem = "剩余 " + remainTime(s.expiresAt() - now);
                gui.drawString(font, Component.literal(rem), r[0] + 4, r[1] + 4, TXT_GOLD_LIGHT, false);
                if (s.cardId().isEmpty()) {
                    centered(gui, font, "未放卡", r, TXT_SUB);
                }
            } else {
                String rem = "剩余 " + remainTime(s.expiresAt() - now);
                gui.drawString(font, Component.literal(rem), r[0] + 4, r[1] + 4, TXT_DIM, false);
                if (!is3D && !s.cardId().isEmpty()) {
                    String owner = font.plainSubstrByWidth(s.owner(), Math.max(8, r[2] - r[0] - 8));
                    int w = font.width(owner);
                    gui.drawString(font, Component.literal(owner),
                        (r[0] + r[2]) / 2 - w / 2, r[3] - 12, TXT_GOLD, false);
                }
            }
        }
    }

    private void drawStatus(GuiGraphics gui, View v, Font font, long now) {
        String text;
        int color;
        if (now < flashUntil && !flashText.isEmpty()) {
            text = flashText;
            color = flashColor;
        } else if (sendingKind != 0) {
            text = "正在等待服务端确认…";
            color = TXT_SUB;
        } else if (state == null) {
            text = "正在获取展示柜数据…（可点右上「刷新」重试）";
            color = TXT_DIM;
        } else if (selectedSlot >= 0 && selectedSlot < SLOTS) {
            KcardCabinetStateS2C.CabinetSlot s = slotAt(selectedSlot, now);
            if (s == null) {
                long cd = cooldownRemaining(now);
                text = SLOT_NAMES[selectedSlot] + " · 空位 · "
                    + (cd > 0 ? "放置冷却中，剩余 " + remainTime(cd) : "免费放置，展示 24 小时");
                color = cd > 0 ? TXT_RED : TXT_SUB;
            } else if (isMine(s)) {
                text = s.cardId().isEmpty()
                    ? "你的展示位（未放卡）· 剩余 " + remainTime(s.expiresAt() - now)
                    : "你的展示位：" + KcardCatalog.title(s.cardId())
                        + " · 剩余 " + remainTime(s.expiresAt() - now);
                color = TXT_GOLD_LIGHT;
            } else {
                text = s.owner() + " 的展示位 · 剩余 " + remainTime(s.expiresAt() - now);
                color = TXT_DIM;
            }
        } else {
            int own = ownDisplaySlot(now);
            long cd = cooldownRemaining(now);
            if (own >= 0) {
                text = "你的展示位（" + SLOT_NAMES[own] + "）· 剩余 "
                    + remainTime(slotAt(own, now).expiresAt() - now) + " · 期间可换卡，时间不重置";
                color = TXT_GOLD_LIGHT;
            } else if (cd > 0) {
                text = "放置冷却中 · 剩余 " + remainTime(cd) + " · 每人展示 24 小时，结束后冷却 12 小时";
                color = TXT_RED;
            } else {
                text = "免费展示 · 每人 24 小时 · 结束后冷却 12 小时";
                color = TXT_SUB;
            }
        }
        if (font.width(text) > v.pw() - 24) {
            text = font.plainSubstrByWidth(text, v.pw() - 32) + "…";
        }
        gui.drawString(font, Component.literal(text), v.px() + 12, v.statusY(), color, false);
    }

    private void drawHint(GuiGraphics gui, View v, Font font, int selectedCard, long now) {
        String hint;
        KcardCabinetStateS2C.CabinetSlot sel = selectedSlot >= 0 ? slotAt(selectedSlot, now) : null;
        if (sel != null && isMine(sel)) {
            hint = "「放卡」更换展示卡（时间不重置）·「取下」立刻空出并进入 12 小时冷却";
        } else if (selectedCard >= 0 && selectedCard < entries.size()) {
            hint = "选中：" + KcardCatalog.title(entries.get(selectedCard).variant().cardId())
                + " · 点空槽后「放卡」免费展示 24 小时";
        } else {
            hint = "左侧选卡 → 点展示位 →「放卡」（免费，每人 24 小时）";
        }
        if (font.width(hint) > v.pw() - 24) {
            hint = font.plainSubstrByWidth(hint, v.pw() - 32) + "…";
        }
        gui.drawString(font, Component.literal(hint), v.px() + 12, v.hintY(), TXT_DIM, false);
    }

    // ---- 交互 ----

    /** 点击槽位热区（浏览界面在 widget 之后、网格之前调用）。返回 true = 已消费。 */
    public boolean mouseClicked(View v, double mouseX, double mouseY, int button, int selectedCard) {
        if (button != 0) return false;
        layout(v);
        for (int i = 0; i < SLOTS; i++) {
            if (!rectValid[i]) continue;
            int[] r = slotRects[i];
            if (mouseX >= r[0] && mouseX <= r[2] && mouseY >= r[1] && mouseY <= r[3]) {
                clickSlot(i, selectedCard);
                return true;
            }
        }
        return false;
    }

    private void clickSlot(int i, int selectedCard) {
        if (state == null) {
            flash("展示柜数据未就绪（可点右上「刷新」重试）", TXT_DIM);
            return;
        }
        long now = System.currentTimeMillis();
        KcardCabinetStateS2C.CabinetSlot s = slotAt(i, now);
        selectedSlot = i;
        if (s == null) {
            long cd = cooldownRemaining(now);
            if (cd > 0) {
                flash(SLOT_NAMES[i] + " 空位 · 放置冷却中，剩余 " + remainTime(cd), TXT_RED);
            } else if (ownDisplaySlot(now) >= 0) {
                flash("你已有展示位，同一时间只能展示一张卡", TXT_DIM);
            } else {
                flash(SLOT_NAMES[i] + " 空位 · 左侧选卡后点「放卡」（免费展示 24 小时）", TXT_SUB);
            }
        } else if (isMine(s)) {
            if (s.cardId().isEmpty()) {
                flash("展示位（未放卡）：左侧选卡后点「放卡」", TXT_SUB);
            } else {
                flash("你的展示位：" + KcardCatalog.title(s.cardId())
                    + " · 剩余 " + remainTime(s.expiresAt() - now), TXT_GOLD_LIGHT);
            }
        } else {
            flash(s.owner() + " 的展示位 · 剩余 " + remainTime(s.expiresAt() - now), TXT_DIM);
        }
        syncButtons(selectedCard);
    }

    // ---- 动作 ----

    private void placeCard() {
        if (sendingKind != 0 || selectedSlot < 0 || selectedSlot >= SLOTS) return;
        KcardVariant v = selectedVariant(lastSel);
        if (v == null) return;
        long now = System.currentTimeMillis();
        KcardCabinetStateS2C.CabinetSlot s = slotAt(selectedSlot, now);
        if (s == null) {
            // 空位：必须没有进行中的展示、且不在 12 小时冷却内
            if (!canStartDisplay(now)) {
                long cd = cooldownRemaining(now);
                flash(cd > 0 ? "放置冷却中：剩余 " + remainTime(cd)
                    : "你已有展示位，同一时间只能展示一张卡", TXT_RED);
                return;
            }
        } else if (!isMine(s)) {
            return;
        } else if (!s.cardId().isEmpty() && sameVariant(s, v)) {
            flash("这张卡已经在展示中了", TXT_DIM);
            return;
        }
        sendingKind = 2;
        sendingSince = now;
        ClientPlayNetworking.send(new KcardCabinetActionC2S(
            KcardCabinetActionC2S.DISPLAY, cabinetPos, selectedSlot, 0, v.key()));
    }

    private void removeCard() {
        if (sendingKind != 0 || selectedSlot < 0 || selectedSlot >= SLOTS) return;
        long now = System.currentTimeMillis();
        KcardCabinetStateS2C.CabinetSlot s = slotAt(selectedSlot, now);
        if (s == null || !isMine(s) || s.cardId().isEmpty()) return;
        sendingKind = 2;
        sendingSince = now;
        ClientPlayNetworking.send(new KcardCabinetActionC2S(
            KcardCabinetActionC2S.DISPLAY, cabinetPos, selectedSlot, 0, ""));
    }

    // ---- 辅助 ----

    private void checkSendTimeout() {
        if (sendingKind == 0) return;
        if (System.currentTimeMillis() - sendingSince > SEND_TIMEOUT_MS) {
            sendingKind = 0;
            flash("处理中：服务端暂无回执，请重开柜子确认真实状态", TXT_DIM);
        }
    }

    private void flash(String text, int color) {
        this.flashText = text == null ? "" : text;
        this.flashColor = color;
        this.flashUntil = System.currentTimeMillis() + FLASH_MS;
    }

    @Nullable
    private KcardVariant selectedVariant(int selectedCard) {
        if (selectedCard < 0 || selectedCard >= entries.size()) return null;
        return entries.get(selectedCard).variant();
    }

    private static boolean sameVariant(KcardCabinetStateS2C.CabinetSlot s, KcardVariant v) {
        return v.cardId().equals(s.cardId()) && v.finish().equals(s.finish())
            && v.back().equals(s.back()) && v.fx().equals(s.fx() == null ? "" : s.fx());
    }

    private static boolean isMine(KcardCabinetStateS2C.CabinetSlot s) {
        Minecraft mc = Minecraft.getInstance();
        return mc.player != null && s != null && !s.owner().isEmpty()
            && s.owner().equals(mc.player.getGameProfile().getName());
    }

    /** 客户端视角的「有效槽」：null/已过期的槽一律视作空位（服务端 ticker 为准，这里是双保险）。 */
    @Nullable
    private KcardCabinetStateS2C.CabinetSlot slotAt(int i, long now) {
        return state == null ? null : liveSlot(state, i, now);
    }

    @Nullable
    private static KcardCabinetStateS2C.CabinetSlot liveSlot(KcardCabinetStateS2C s, int i, long now) {
        KcardCabinetStateS2C.CabinetSlot sl = s.slots()[i];
        return (sl == null || now >= sl.expiresAt()) ? null : sl;
    }

    /**
     * 当前快照里自己的展示位下标（-1 = 没有）。
     * 同一时间只能有一个展示位；快照里若还有旧版付费租约，也按同一口径识别。
     */
    private int ownDisplaySlot(long now) {
        if (state == null) return -1;
        for (int i = 0; i < SLOTS; i++) {
            KcardCabinetStateS2C.CabinetSlot s = state.slots()[i];
            if (s != null && now < s.expiresAt() && isMine(s)) return i;
        }
        return -1;
    }

    /** 现在能否在空位新开一轮展示（没有进行中的展示 + 不在 12 小时冷却内）。 */
    private boolean canStartDisplay(long now) {
        return state != null && ownDisplaySlot(now) < 0 && cooldownRemaining(now) <= 0;
    }

    /**
     * 放置冷却剩余毫秒（0 = 不在冷却）。展示进行中恒 0。
     * 面板打开期间展示自然到期时，服务端下发的 cooldownUntil 不会自动更新——
     * 这里用快照里自己那条展示的 expiresAt + 12h 就地推导，与服务端口径一致。
     */
    private long cooldownRemaining(long now) {
        if (state == null) return 0L;
        if (ownDisplaySlot(now) >= 0) return 0L;
        long until = state.cooldownUntil();
        for (int i = 0; i < SLOTS; i++) {
            KcardCabinetStateS2C.CabinetSlot s = state.slots()[i];
            if (s != null && isMine(s)) {
                until = Math.max(until, s.expiresAt() + KcardCabinetStateS2C.COOLDOWN_MS);
            }
        }
        return Math.max(0L, until - now);
    }

    /** 剩余时间文案：{@code 23h59m}（不足 1 小时只显示分钟）。 */
    private static String remainTime(long ms) {
        long m = Math.max(0L, ms) / 60_000L;
        long h = m / 60L;
        long min = m % 60L;
        return h > 0 ? h + "h" + (min < 10 ? "0" : "") + min + "m" : min + "m";
    }

    private static void outline(GuiGraphics gui, int[] r, int color, int t) {
        gui.fill(r[0], r[1], r[2], r[1] + t, color);
        gui.fill(r[0], r[3] - t, r[2], r[3], color);
        gui.fill(r[0], r[1] + t, r[0] + t, r[3] - t, color);
        gui.fill(r[2] - t, r[1] + t, r[2], r[3] - t, color);
    }

    private static void centered(GuiGraphics gui, Font font, String text, int[] r, int color) {
        int w = font.width(text);
        gui.drawString(font, Component.literal(text),
            (r[0] + r[2]) / 2 - w / 2, (r[1] + r[3]) / 2 - 4, color, false);
    }
}
