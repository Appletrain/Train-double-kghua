package com.cowboymod.kcard.client;

import com.cowboymod.kcard.KcardCatalog;
import com.cowboymod.kcard.KcardVariant;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import org.joml.Vector3f;

/**
 * K卡 3D 展示界面：右键手持卡片打开（S2C，服务端发起）。
 *
 * <p>绘制复用世界路径同一核心 {@link KcardHoloRenderer}（同着色器、同几何、同 pass 顺序、同 GL 纪律），
 * 屏内观感与手持一致。GUI 正交相机空间（+x 右 / +y 下 / +z 朝观察者）下：
 * <ul>
 *   <li>姿态链 = 屏幕中心 → yaw(Y) → pitch(X) → 等比缩放 → <b>y 反射</b>（模型 +y 向上 → 屏幕向上）
 *       → 卡片居中平移；</li>
 *   <li>uView 用 {@link KcardHoloRenderer#viewFromLocalToScreen}（正交无相机位置语义：观察方向
 *       (0,0,1) 经姿态逆变换回卡片本地空间）；死正恒 (0,0,1) → Δ≡0，即网站死正烘焙图；</li>
 *   <li>深度测试保持开启 + 写深度（GameRenderer 在 Screen 渲染前已清深度缓冲；GUI 批次自身不测
 *       深度——{@code GuiGraphics.flush()} 字节码实证——故我们的深度写入不影响后续 GUI 元素），
 *       正/背面遮挡由硬件深度正确解决，三个 pass 顺序与世界路径完全一致。</li>
 *   <li>光照显式接管：绘制前 {@code RenderSystem.setShaderLights}(偏正面主光 + 正上方补光)，不继承
 *       HUD 快捷栏物品遗留的光方向对（持卡时是 3D 档，会让死正偏暗、上亮下暗过头）——
 *       动机与实测亮度剖面见 DISPLAY_LIGHT_0 / DISPLAY_LIGHT_1 常量注释。</li>
 * </ul>
 *
 * <p>交互：拖拽旋转（yaw 自由 / pitch ±60°）、松手惯性、单击翻转 180°（200ms 缓动）、滚轮缩放、
 * ESC 关闭。降级：动态路径不可用 → 静态双面（与世界路径同一回退链）；卡面素材缺失 → 占位矩形；
 * 绘制异常 → {@link KcardClient#reportRenderFailure} 熔断（连续异常本局静态化）。
 */
public class KcardDisplayScreen extends Screen {
    // —— 交互常量（手感集中在这里，可整体微调） ——
    private static final float DRAG_SENS = 0.35f;        // 拖拽灵敏度（度/像素）
    private static final float PITCH_LIMIT = 60f;        // 俯仰限幅（度）
    private static final float INERTIA_DAMP = 5.5f;      // 惯性指数衰减（1/s）
    private static final float INERTIA_MIN = 4f;         // 惯性停止阈值（度/秒）
    private static final float INERTIA_MAX = 900f;       // 惯性初速上限（度/秒）
    private static final long CLICK_NS = 200_000_000L;   // 单击判定：时长（纳秒）
    private static final float CLICK_MOVE_PX = 4f;       // 单击判定：累计位移（GUI 像素）
    private static final float FLIP_SECONDS = 0.2f;      // 单击翻转时长
    private static final float ZOOM_MIN = 0.6f;          // 缩放下限（相对基准尺寸）
    private static final float ZOOM_MAX = 2.2f;          // 缩放上限
    private static final double ZOOM_STEP = 0.12;        // 每格滚轮缩放比例
    private static final float BASE_COVER = 0.55f;       // 基准尺寸：卡高 ≈ 屏高 55%（zoom=1）
    private static final float CARD_HEIGHT = 1.5f;       // 卡片模型高度（y ∈ [-0.25, 1.25]）

    // —— 展示屏光照（显式接管光方向，不继承 HUD 遗留） ——
    // 为什么必须显式设：帧序（javap 实证 GameRenderer.render）= GUI 阶段起点 Lighting.setupFor3DItems()
    // → HUD 的每个物品各自 setupForFlatItems / setupFor3DItems → Screen 渲染。本屏继承的是「快捷栏最后
    // 一个物品」留下的方向对；持卡时 K 卡是 3D 模型（elements、无 parent、gui_light=side → isGui3d），
    // 快捷栏按 3D 档渲染 → 展示屏继承 3D 方向对：死正亮度仅 ~0.51（用户所见「一开始有点暗」）、上翻 1.0 /
    // 下翻 0.4（「灯光似乎是在顶部」）。RenderSystem.setShaderLights 只存引用、无 getter 无法读取或恢复；
    // 也无需恢复——本设置只影响本帧此后的绘制（本屏绘制是本帧最后一次受光照影响的绘制，其后仅
    // renderSavingIndicator，无光照依赖）；下一帧世界/各 GUI 上下文照常各自重设（原版 HUD 本就每帧
    // 反复改这对方向，世界观感不受影响，我们的行为与「最后一个 GUI 物品」完全等价）。
    // 目标（用户：「灯光改正面一些」「一展示出来是正常亮度」「旋转明暗的区别也还要」「上面更亮一点点，下面暗」）：
    // 主光偏正面 + 略向上倾（-y = 屏幕上方），副光正上方补光。方向在卡片姿态空间给出（+x 右 / +y 下 /
    // +z 朝观察者）——法线在 CPU 侧经 pose 变换（KcardHoloRenderer pass 的 setNormal），同一空间直接点乘。
    // 亮度 = 原版 minecraft_mix_light 公式（light.glsl）：min(1, (max(0,d0·n)+max(0,d1·n)) * 0.6 + 0.4)。
    // 实测亮度剖面：死正 0.97 / 上翻25° 1.00 / 上翻60° 1.00 / 下翻25° 0.84 / 下翻60° 0.52 /
    // 侧转25° 0.92 / 侧转60° 0.69 —— 初始即正常亮度，旋转明暗保留，上亮下暗；
    // 翻面时背面法线经 yaw180 后同为 (0,0,1) → 同一曲线，翻到背面不会发暗。
    private static final Vector3f DISPLAY_LIGHT_0 = new Vector3f(0f, -0.33f, 1f).normalize();
    private static final Vector3f DISPLAY_LIGHT_1 = new Vector3f(0f, -1f, 0f);

    private final KcardVariant variant;
    private final ResourceLocation front;   // 构造时解析缓存（逐帧查询在资源重载期可能闪 null）
    private final ResourceLocation back;
    /** 返回目标：从浏览界面「3D 查看」进入时指向浏览界面（ESC 返回）；null = 右键手持打开，ESC 直接关（原行为）。 */
    private final Screen parentScreen;

    private float yaw;
    private float pitch;
    private float zoom = 1f;
    private float velYaw;                   // 度/秒（拖拽低通估计 → 松手惯性初速）
    private float velPitch;

    private boolean dragging;
    private long dragStartNanos;
    private long dragLastNanos;
    private float dragDistance;             // 累计 |dx|+|dy|，单击判定用

    private boolean flipActive;             // 单击翻转动画
    private float flipFromYaw;
    private float flipToYaw;
    private long flipStartNanos;

    private long lastFrameNanos = System.nanoTime();

    public KcardDisplayScreen(KcardVariant variant) {
        this(variant, null);
    }

    public KcardDisplayScreen(KcardVariant variant, Screen parent) {
        super(Component.literal(titleOf(variant)));
        this.variant = variant;
        this.front = KcardTextures.front(variant);
        ResourceLocation b = KcardTextures.back(variant.back());
        this.back = (b != null) ? b : this.front;
        this.parentScreen = parent;
    }

    /** 窗口标题：卡名 · 烫色 · 卡背[ · 特效]（无特效不加——super() 只能吃静态表达式）。 */
    private static String titleOf(KcardVariant v) {
        String fx = KcardCatalog.fxLabel(v.fx());
        return KcardCatalog.title(v.cardId()) + " · "
            + KcardCatalog.finishLabel(v.finish()) + " · " + KcardCatalog.backLabel(v.back())
            + (fx.isEmpty() ? "" : " · " + fx);
    }

    /** ESC 关闭：从浏览界面进来的返回浏览界面（列表已在手，无需重查网站），否则保持原行为。 */
    @Override
    public void onClose() {
        if (this.minecraft != null && parentScreen != null) {
            this.minecraft.setScreen(parentScreen);
        } else {
            super.onClose();
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false; // 世界继续跑（开着界面也能被怪打，与多数展示类界面一致）
    }

    @Override
    public void renderBackground(GuiGraphics gui, int mouseX, int mouseY, float partialTick) {
        super.renderBackground(gui, mouseX, mouseY, partialTick); // 世界模糊 + 标准暗化
        gui.fill(0, 0, this.width, this.height, 0xC8000008);      // 再压一层（比 M3 深一档，向浏览界面「高级黑」靠）
    }

    @Override
    public void render(GuiGraphics gui, int mouseX, int mouseY, float partialTick) {
        updateMotion();
        super.render(gui, mouseX, mouseY, partialTick); // 背景 +（无 widget）
        drawCard(gui);
        drawHud(gui); // 后画：批次在帧末落地，天然覆盖在卡上
    }

    private void drawCard(GuiGraphics gui) {
        if (this.front == null) {
            drawPlaceholder(gui);
            return;
        }
        float s = BASE_COVER * this.height / CARD_HEIGHT * this.zoom;

        // 立即绘制前先落地 GUI 批次（flush = 关深度→endBatch→开深度，避免撞批次状态；
        // 之后 GameRenderer 本帧已清过深度，Self-occlusion 用的深度缓冲是干净的）。
        gui.flush();

        // 显式设定展示屏光方向（见 DISPLAY_LIGHT_* 常量注释），须在任何受光照绘制之前：
        // 动态路径的着色器在 apply 时、静态路径的批次在 endBatch() 时都会读取当前方向对。
        RenderSystem.setShaderLights(DISPLAY_LIGHT_0, DISPLAY_LIGHT_1);

        PoseStack pose = gui.pose();
        pose.pushPose();
        try {
            pose.translate(this.width / 2f, this.height / 2f, 100f); // z 稍抬（GUI 中 z 越大越近，压在背景上）
            pose.mulPose(Axis.YP.rotationDegrees(this.yaw));
            pose.mulPose(Axis.XP.rotationDegrees(this.pitch));
            pose.scale(s, s, s);
            pose.scale(1f, -1f, 1f);            // GUI +y 向下 → 模型 +y 向上（仅 y 反射，文字不镜像）
            pose.translate(-0.5f, -0.5f, -0.5f); // 卡片中心 (0.5, 0.5, 0.5) 归零
            if (KcardClient.dynamicEnabled() && KcardClient.shader() != null) {
                KcardHoloRenderer.drawHolo(pose, this.variant, this.front, this.back,
                    KcardHoloRenderer.viewFromLocalToScreen(pose),
                    KcardClient.swingEnabled(),          // 展示台 = 网站 hero：静止也有缓摆
                    LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY,
                    false);                              // 不画侧边条：斜角度下它是无图案灰板，压在卡缘像遮罩
            } else {
                MultiBufferSource.BufferSource buffers = gui.bufferSource();
                KcardHoloRenderer.drawStatic(pose, buffers, this.front, this.back,
                    LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY);
                buffers.endBatch(); // 回退路径批次立即落地
            }
        } catch (Throwable t) {
            KcardClient.reportRenderFailure(t); // 复用熔断：连续异常 → 本局回退静态
        } finally {
            pose.popPose();
        }
    }

    private void drawPlaceholder(GuiGraphics gui) {
        int h = (int) (BASE_COVER * this.height * this.zoom);
        int w = h * 2 / 3; // 卡 2:3
        int x = (this.width - w) / 2;
        int y = (this.height - h) / 2;
        gui.fill(x, y, x + w, y + h, 0xFF2A2E38);
        gui.drawCenteredString(this.font, "卡面素材缺失：" + this.variant.cardId(),
            this.width / 2, this.height / 2 - 4, 0xFFFFD76A);
    }

    private void drawHud(GuiGraphics gui) {
        // 配色对齐网站「高级黑」→ 与 KcardBrowseScreen 常量成对（传说金 #e8b64c / 次字 #98989d）
        gui.drawCenteredString(this.font, this.getTitle(), this.width / 2, 16, 0xFFE8B64C);
        gui.drawCenteredString(this.font, "拖拽旋转 · 单击翻转 · 滚轮缩放 · ESC 关闭",
            this.width / 2, this.height - 28, 0xFF98989D);
        if (!(KcardClient.dynamicEnabled() && KcardClient.shader() != null)) {
            gui.drawCenteredString(this.font,
                "动态全息不可用，已回退静态卡面（客户端配置 dynamicShader / 着色器未就绪）",
                this.width / 2, this.height - 42, 0xFFFFD76A);
        }
    }

    // ---- 交互状态机 ----

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (super.mouseClicked(mouseX, mouseY, button)) return true; // 未来 widget 优先
        if (button != 0) return false;
        this.dragging = true;
        this.dragDistance = 0f;
        this.dragStartNanos = this.dragLastNanos = System.nanoTime();
        this.velYaw = this.velPitch = 0f; // 按住即刹停惯性
        if (this.flipActive) {            // 拖拽中断翻转：停在当前角度
            this.flipActive = false;
            this.yaw = Mth.wrapDegrees(this.yaw);
        }
        return true;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (!this.dragging || button != 0) return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
        long now = System.nanoTime();
        float dt = Math.max(1e-3f, (now - this.dragLastNanos) / 1.0e9f);
        float dYaw = (float) dragX * DRAG_SENS;   // 右拖 → 卡面右转（跟手）
        float dPitch = -(float) dragY * DRAG_SENS; // 下拖 → 顶边倒向观察者（跟手）
        this.yaw += dYaw;
        this.pitch = Mth.clamp(this.pitch + dPitch, -PITCH_LIMIT, PITCH_LIMIT);
        this.dragDistance += (float) (Math.abs(dragX) + Math.abs(dragY));
        // 低通估计即时速度 → 松手惯性初速（帧率无关）
        this.velYaw = Mth.lerp(0.35f, this.velYaw, Mth.clamp(dYaw / dt, -INERTIA_MAX, INERTIA_MAX));
        this.velPitch = Mth.lerp(0.35f, this.velPitch, Mth.clamp(dPitch / dt, -INERTIA_MAX, INERTIA_MAX));
        this.dragLastNanos = now;
        return true;
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == 0 && this.dragging) {
            this.dragging = false;
            long now = System.nanoTime();
            boolean quick = now - this.dragStartNanos <= CLICK_NS;
            boolean still = this.dragDistance <= CLICK_MOVE_PX;
            if (quick && still) {
                startFlip();
            } else if ((now - this.dragLastNanos) / 1.0e9f > 0.15f) {
                this.velYaw = this.velPitch = 0f; // 松手前已停住：不给惯性
            }
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (scrollY != 0.0) {
            this.zoom = Mth.clamp((float) (this.zoom * Math.pow(1.0 + ZOOM_STEP, scrollY)), ZOOM_MIN, ZOOM_MAX);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    private void startFlip() {
        this.flipActive = true;
        this.flipFromYaw = this.yaw;
        this.flipToYaw = this.yaw + 180f; // 连点累加（不重置），动画结束统一 wrap
        this.flipStartNanos = System.nanoTime();
        this.velYaw = this.velPitch = 0f;
    }

    /** 用真实 dt 推进翻转/惯性（与帧率无关）；render 每帧调用。 */
    private void updateMotion() {
        long now = System.nanoTime();
        float dt = Mth.clamp((now - this.lastFrameNanos) / 1.0e9f, 1e-4f, 0.1f); // 卡顿大跳保护
        this.lastFrameNanos = now;

        if (this.flipActive) {
            float t = (now - this.flipStartNanos) / 1.0e9f / FLIP_SECONDS;
            if (t >= 1f) {
                this.yaw = Mth.wrapDegrees(this.flipToYaw);
                this.flipActive = false;
            } else {
                float e = 1f - (1f - t) * (1f - t) * (1f - t); // easeOutCubic：点按的脆感
                this.yaw = Mth.lerp(e, this.flipFromYaw, this.flipToYaw);
            }
            return;
        }
        if (this.dragging) return;
        if (this.velYaw != 0f || this.velPitch != 0f) {
            this.yaw += this.velYaw * dt;
            this.pitch = Mth.clamp(this.pitch + this.velPitch * dt, -PITCH_LIMIT, PITCH_LIMIT);
            float decay = (float) Math.exp(-INERTIA_DAMP * dt);
            this.velYaw *= decay;
            this.velPitch *= decay;
            if (Math.abs(this.velYaw) < INERTIA_MIN) this.velYaw = 0f;
            if (Math.abs(this.velPitch) < INERTIA_MIN) this.velPitch = 0f;
            if (this.pitch >= PITCH_LIMIT || this.pitch <= -PITCH_LIMIT) this.velPitch = 0f;
            this.yaw = Mth.wrapDegrees(this.yaw);
        }
    }
}
