package com.cowboymod.knife.client;

import com.cowboymod.CowboyMod;
import com.habitrain.lottery.client.gui.SkinWardrobeScreen;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 在上游「皮肤柜」里给一一刃加「动作开 / 动作关」按钮（替代 YiyiBladeActionButtonMixin）。
 *
 * <p>走 Fabric Screen API：AFTER_INIT 时通过 {@code Screens.getButtons(screen)} 往
 * SkinWardrobeScreen 里追加按钮，BEFORE_RENDER 时按上游按钮位置/当前选中皮肤刷新布局。
 * 上游私有的选中状态/按钮/布局字段保持只读反射（与原按钮实现一致），不再改动上游字节码。</p>
 */
public final class YiyiBladeActionButton {

    private static Field selectedField;
    private static Field typeIndexField;
    private static Field equipField;
    private static Field layoutField;
    private static Field soundField;
    private static Method detailWidthMethod;
    private static boolean reflectTried;
    private static boolean reflectOk;

    private YiyiBladeActionButton() {}

    public static void register() {
        ScreenEvents.AFTER_INIT.register((client, screen, scaledWidth, scaledHeight) -> {
            if (!(screen instanceof SkinWardrobeScreen)) return;
            attach(screen);
        });
    }

    private static void attach(Screen screen) {
        Button button = Button.builder(Component.literal("动作开"), b ->
                        YiyiBladeActionClient.sendToggle(!YiyiBladeActionClient.localEnabled()))
                .bounds(0, 0, 80, 20)
                .build();
        button.visible = false;
        Screens.getButtons(screen).add(button);
        ScreenEvents.beforeRender(screen).register((s, graphics, mouseX, mouseY, tickDelta) ->
                refresh(s, button));
    }

    private static void refresh(Screen screen, Button button) {
        if (button == null) return;
        if (!ensureReflection()) {
            button.visible = false;
            return;
        }
        try {
            String selected = (String) selectedField.get(screen);
            int typeIndex = typeIndexField.getInt(screen);
            boolean show = typeIndex == 0 && "yiyi_blade".equals(selected);
            if (!show) {
                button.visible = false;
                return;
            }
            Object equipObj = equipField.get(screen);
            if (!(equipObj instanceof Button equip)) {
                button.visible = false;
                return;
            }
            Object layout = layoutField.get(screen);
            if (layout == null) {
                button.visible = false;
                return;
            }
            Object sound = soundField == null ? null : soundField.get(screen);
            if (sound instanceof Button soundButton && soundButton.visible) {
                button.visible = false;
                return;
            }
            int total = (int) detailWidthMethod.invoke(layout) - 16;
            int half = (total - 4) / 2;
            if (half < 40) half = 40;
            equip.setWidth(half);
            button.setX(equip.getX() + half + 4);
            button.setY(equip.getY());
            button.setWidth(Math.max(40, total - half - 4));
            button.setMessage(Component.literal(
                    YiyiBladeActionClient.localEnabled() ? "动作开" : "动作关"));
            button.visible = true;
        } catch (Throwable t) {
            reflectOk = false;
            button.visible = false;
            CowboyMod.LOGGER.warn("[一一刃] 皮肤柜动作按钮布局失败（本代隐藏按钮）", t);
        }
    }

    private static boolean ensureReflection() {
        if (reflectTried) return reflectOk;
        reflectTried = true;
        try {
            selectedField = SkinWardrobeScreen.class.getDeclaredField("selected");
            selectedField.setAccessible(true);
            typeIndexField = SkinWardrobeScreen.class.getDeclaredField("typeIndex");
            typeIndexField.setAccessible(true);
            equipField = SkinWardrobeScreen.class.getDeclaredField("equip");
            equipField.setAccessible(true);
            layoutField = SkinWardrobeScreen.class.getDeclaredField("layout");
            layoutField.setAccessible(true);
            try {
                soundField = SkinWardrobeScreen.class.getDeclaredField("sound");
                soundField.setAccessible(true);
            } catch (NoSuchFieldException ignored) {
                soundField = null;
            }
            Class<?> layoutClass = Class.forName("com.habitrain.lottery.client.gui.WardrobeLayout");
            detailWidthMethod = layoutClass.getMethod("detailWidth");
            detailWidthMethod.setAccessible(true);
            reflectOk = true;
        } catch (Throwable t) {
            reflectOk = false;
            CowboyMod.LOGGER.warn("[一一刃] 皮肤柜动作按钮反射初始化失败（本代隐藏按钮）", t);
        }
        return reflectOk;
    }
}
