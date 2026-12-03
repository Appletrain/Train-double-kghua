package com.cowboymod.mixin.client;

import com.cowboymod.CowboyMod;
import com.cowboymod.knife.client.YiyiBladeActionClient;
import com.habitrain.lottery.client.gui.SkinWardrobeScreen;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 在上游「皮肤柜」里给一一刃加一个「动作开 / 动作关」按钮（3.4.88）。
 *
 * <p>用户口径（2026-11-11 第五条）：「一一刃单独设置一个按钮，跟枪那边的按钮一样，只不过这个
 * 按钮名为动作开或动作关，开启状态下动作以第三人称外放，关闭情况下别人视角也就是第三人称还是
 * 现在这版的上游动作，只有一一刃加这个开关。」
 *
 * <p>摆放完全照上游「声音」按钮的做法：选中 {@code knife/yiyi_blade} 时出现在装备按钮右侧，
 * 装备按钮让出一半宽度（{@code (W−4)/2}，与上游音效按钮同款）。上游是 private 字段 / 包内
 * 类型，不能 {@code @Shadow}，所以用反射取 {@code equip} / {@code layout}；取不到就只隐藏按钮，
 * 不影响皮肤柜本身。
 *
 * <p>按钮状态每帧在 {@code render} TAIL 刷新（{@code updateControls} 不是每帧都跑，
 * 服务端开关同步回来后文案要能立刻变）。
 */
@Mixin(SkinWardrobeScreen.class)
public abstract class YiyiBladeActionButtonMixin {

    @Shadow private String selected;
    @Shadow private int typeIndex;

    @Unique private Button cowboy$actionButton;

    @Unique private static Field cowboy$equipField;
    @Unique private static Field cowboy$layoutField;
    @Unique private static Field cowboy$soundField;
    @Unique private static Method cowboy$detailWidthMethod;
    @Unique private static boolean cowboy$reflectTried;
    @Unique private static boolean cowboy$reflectOk;

    @Inject(method = "init", at = @At("TAIL"))
    private void cowboy$addActionButton(CallbackInfo ci) {
        @SuppressWarnings("DataFlowIssue")
        Button button = Button.builder(Component.literal("动作开"), b ->
                YiyiBladeActionClient.sendToggle(!YiyiBladeActionClient.localEnabled()))
                .bounds(0, 0, 80, 20)
                .build();
        button.visible = false;
        cowboy$actionButton = button;
        ((ScreenWidgetInvoker) (Object) this).cowboy$addRenderableWidget(button);
    }

    @Inject(method = "updateControls", at = @At("TAIL"))
    private void cowboy$layoutActionButton(CallbackInfo ci) {
        cowboy$refreshActionButton();
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void cowboy$renderActionButton(CallbackInfo ci) {
        cowboy$refreshActionButton();
    }

    @Unique
    private void cowboy$refreshActionButton() {
        Button button = cowboy$actionButton;
        if (button == null) return;

        boolean show = typeIndex == 0 && "yiyi_blade".equals(selected);
        if (!show) {
            button.visible = false;
            return;
        }
        if (!cowboy$ensureReflection()) {
            button.visible = false;
            return;
        }
        try {
            Object equipObj = cowboy$equipField.get(this);
            if (!(equipObj instanceof Button equip)) {
                button.visible = false;
                return;
            }
            Object layout = cowboy$layoutField.get(this);
            if (layout == null) {
                button.visible = false;
                return;
            }
            // 上游「声音」按钮可见时它已经占了右半边；一一刃没有声音（SkinSounds 不支持），
            // 正常不会发生。万一上游以后加了，避免两个按钮叠在一起，只显示上游那个。
            Object sound = cowboy$soundField == null ? null : cowboy$soundField.get(this);
            if (sound instanceof Button soundButton && soundButton.visible) {
                button.visible = false;
                return;
            }

            int total = (int) cowboy$detailWidthMethod.invoke(layout) - 16;
            int half = (total - 4) / 2;
            if (half < 40) half = 40;   // 极端窄屏：按钮至少留一点可点面积
            equip.setWidth(half);
            button.setX(equip.getX() + half + 4);
            button.setY(equip.getY());
            button.setWidth(Math.max(40, total - half - 4));
            button.setMessage(Component.literal(
                    YiyiBladeActionClient.localEnabled() ? "动作开" : "动作关"));
            button.visible = true;
        } catch (Throwable t) {
            cowboy$reflectOk = false;
            button.visible = false;
            CowboyMod.LOGGER.warn("[一一刃] 皮肤柜动作按钮布局失败（本代隐藏按钮）", t);
        }
    }

    @Unique
    private static boolean cowboy$ensureReflection() {
        if (cowboy$reflectTried) return cowboy$reflectOk;
        cowboy$reflectTried = true;
        try {
            cowboy$equipField = SkinWardrobeScreen.class.getDeclaredField("equip");
            cowboy$equipField.setAccessible(true);
            cowboy$layoutField = SkinWardrobeScreen.class.getDeclaredField("layout");
            cowboy$layoutField.setAccessible(true);
            try {
                cowboy$soundField = SkinWardrobeScreen.class.getDeclaredField("sound");
                cowboy$soundField.setAccessible(true);
            } catch (NoSuchFieldException ignored) {
                cowboy$soundField = null;   // 上游换字段名：只是少一层防重叠
            }
            Class<?> layoutClass = Class.forName(
                    "com.habitrain.lottery.client.gui.WardrobeLayout");
            cowboy$detailWidthMethod = layoutClass.getMethod("detailWidth");
            cowboy$detailWidthMethod.setAccessible(true);
            cowboy$reflectOk = true;
        } catch (Throwable t) {
            cowboy$reflectOk = false;
            CowboyMod.LOGGER.warn("[一一刃] 皮肤柜动作按钮反射初始化失败（本代隐藏按钮）", t);
        }
        return cowboy$reflectOk;
    }
}
