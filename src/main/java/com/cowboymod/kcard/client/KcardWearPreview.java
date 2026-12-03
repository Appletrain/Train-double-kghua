package com.cowboymod.kcard.client;

import com.cowboymod.kcard.KcardVariant;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 浏览界面右侧的人模佩戴预览（拖拽旋转 + 实时试戴）。
 *
 * <p>渲染走原版 {@link InventoryScreen#renderEntityInInventory}——与皮肤模组同款人模、同款数学。
 * 数学参数逐字节复刻 1.21.1 {@code renderEntityInInventoryFollowsMouse}（javap 实证），
 * 仅两处按 M5 设计偏离（记录在案）：
 * <ul>
 *   <li>鼠标推导角 → 拖拽状态（{@code yawDeg/pitchDeg} 直接用角度，pitch 限 ±35°）；</li>
 *   <li><b>头部不做原版 2× 旋转</b>：原版 yRot=180+h*40 而 body=180+h*20（头多转一倍），
 *       只在 ±31° 小范围成立；拖拽可到 360°，若照抄会脖子拧断 → body/head 统一 180+yawDeg。</li>
 * </ul>
 * 另注：{@code ÷ getScale()} 补偿在原版 FollowsMouse 内部做——我们直接调低层
 * {@code renderEntityInInventory}，所以这里自行除；translation.y = bbHeight/2（yOffset=0）。
 *
 * <p>试戴覆盖：{@link #setOverride} 在人模渲染期间挂静态覆盖（渲染线程局部：set→render→clear
 * 同帧同线程），{@link KcardWearLayer} 仅对本机玩家读它；不挂覆盖时人模显示真实佩戴（组件值）。
 * 原版背包界面的人模走同一条渲染链 → 佩戴卡天然可见（白赚，无需改动背包界面）。
 */
public final class KcardWearPreview {
    private static final float DRAG_YAW_SENS = 0.8f;    // 度/像素（横拖全宽 ≈ 大半圈）
    private static final float DRAG_PITCH_SENS = 0.6f;  // 度/像素
    private static final float PITCH_LIMIT = 35f;       // 俯仰限幅（度）
    private static final float HEIGHT_FRACTION = 0.88f; // 人模高 ≈ 预览区高 ×0.88

    // —— 试戴覆盖（渲染线程局部） ——
    private static boolean overrideActive;
    @Nullable private static KcardVariant overrideVariant;
    private static byte overrideSlot;

    public KcardWearPreview() {}

    // ---- 静态覆盖 ----

    /** 挂上试戴覆盖（variant=null 等价于 clearOverride）。 */
    public static void setOverride(@Nullable KcardVariant variant, byte slot) {
        overrideActive = variant != null;
        overrideVariant = variant;
        overrideSlot = slot;
    }

    public static void clearOverride() {
        overrideActive = false;
        overrideVariant = null;
    }

    /** 层内优先级判断：覆盖只在「激活 且 正在渲染本机玩家」时生效。 */
    public static boolean overrideAppliesTo(Player player) {
        return overrideActive && Minecraft.getInstance().player == player;
    }

    @Nullable public static KcardVariant overrideVariant() {
        return overrideVariant;
    }

    public static byte overrideSlot() {
        return overrideSlot;
    }

    // ---- 拖拽状态（每界面实例一份） ----

    private float yawDeg;
    private float pitchDeg;
    private boolean dragging;
    private double lastX;
    private double lastY;

    public boolean beginDrag(double mouseX, double mouseY) {
        this.dragging = true;
        this.lastX = mouseX;
        this.lastY = mouseY;
        return true;
    }

    public void drag(double mouseX, double mouseY) {
        if (!dragging) return;
        float dx = (float) (mouseX - lastX);
        float dy = (float) (mouseY - lastY);
        this.lastX = mouseX;
        this.lastY = mouseY;
        this.yawDeg -= dx * DRAG_YAW_SENS;      // 右拖 → 脸转向观察者右侧（与原版鼠标右一致）
        this.pitchDeg = Mth.clamp(this.pitchDeg - dy * DRAG_PITCH_SENS, -PITCH_LIMIT, PITCH_LIMIT);
        this.yawDeg = Mth.wrapDegrees(this.yawDeg);
    }

    public void endDrag() {
        this.dragging = false;
    }

    public boolean isDragging() {
        return dragging;
    }

    // ---- 渲染 ----

    /** 在 [x1,y1,x2,y2] 内渲染人模（自带 scissor；内部就地改/还原实体旋转，与 vanilla 同款）。 */
    public void render(GuiGraphics gui, int x1, int y1, int x2, int y2, LivingEntity entity) {
        float cx = (x1 + x2) / 2f;
        float cy = (y1 + y2) / 2f;
        float scale = (y2 - y1) * HEIGHT_FRACTION / entity.getBbHeight() / entity.getScale();

        Quaternionf q2 = new Quaternionf().rotateX(this.pitchDeg * Mth.DEG_TO_RAD);
        Quaternionf q1 = new Quaternionf().rotateZ((float) Math.PI).mul(q2);

        gui.enableScissor(x1, y1, x2, y2);
        float body = entity.yBodyRot;
        float yRot = entity.getYRot();
        float xRot = entity.getXRot();
        float headO = entity.yHeadRotO;
        float head = entity.yHeadRot;
        try {
            entity.yBodyRot = 180f + this.yawDeg;
            entity.setYRot(180f + this.yawDeg);
            entity.setXRot(-this.pitchDeg);
            entity.yHeadRot = 180f + this.yawDeg;
            entity.yHeadRotO = 180f + this.yawDeg;
            // 包一层 try/finally：原版方法正常不抛，但渲染链里的 KcardWearLayer 是我们自己的代码，
            // 一旦异常也要保证实体旋转还原（否则玩家在世界里就歪了）。
            InventoryScreen.renderEntityInInventory(gui, cx, cy, scale,
                new Vector3f(0f, entity.getBbHeight() / 2f, 0f), q1, q2, entity);
        } finally {
            entity.yBodyRot = body;
            entity.setYRot(yRot);
            entity.setXRot(xRot);
            entity.yHeadRotO = headO;
            entity.yHeadRot = head;
            gui.disableScissor();
        }
    }
}
