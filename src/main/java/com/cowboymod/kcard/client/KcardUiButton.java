package com.cowboymod.kcard.client;

import com.cowboymod.CowboyMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

/**
 * 浏览界面的黑金按钮 / 胶囊 chip（网站「高级黑」样式的游戏内移植）。
 *
 * <p>背景走 GUI 精灵九宫格（tools/make_kcard_ui_textures.py 生成，带 .mcmeta nine_slice），
 * {@code blitSprite} 拉伸；文字无阴影、垂直居中；禁用态统一退化为中性底 + 半透明文字。
 * 色值与 {@link KcardBrowseScreen} 顶部常量对齐，改一起改。
 */
public class KcardUiButton extends Button {
    public enum Style { NORMAL, PRIMARY, GHOST, CHIP }

    private static final ResourceLocation SPRITE_BTN = sprite("btn");
    private static final ResourceLocation SPRITE_BTN_HOVER = sprite("btn_hover");
    private static final ResourceLocation SPRITE_PRIMARY = sprite("btn_primary");
    private static final ResourceLocation SPRITE_PRIMARY_HOVER = sprite("btn_primary_hover");
    private static final ResourceLocation SPRITE_GHOST = sprite("btn_ghost");
    private static final ResourceLocation SPRITE_CHIP = sprite("chip");
    private static final ResourceLocation SPRITE_CHIP_ON = sprite("chip_on");

    // 文字色（网站色板：主字 #f5f5f7 / 次字 #98989d / 箔金 #ffe9a8 / 深字 #1c1c1e）
    private static final int TXT_MAIN = 0xFFF5F5F7;
    private static final int TXT_HOVER = 0xFFFFFFFF;
    private static final int TXT_SUB = 0xFF98989D;
    private static final int TXT_GOLD = 0xFFFFE9A8;
    private static final int TXT_DARK = 0xFF1C1C1E;
    private static final int TXT_DISABLED = 0x59F5F5F7;

    private final Style style;
    private boolean selected;

    public KcardUiButton(int x, int y, int w, int h, Component message, Style style, OnPress onPress) {
        super(x, y, w, h, message, onPress, DEFAULT_NARRATION);
        this.style = style;
    }

    public void setSelected(boolean selected) {
        this.selected = selected;
    }

    public boolean isSelected() {
        return selected;
    }

    private static ResourceLocation sprite(String name) {
        return ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "kcard/" + name);
    }

    @Override
    public void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        boolean hover = this.isHoveredOrFocused() && this.active;
        ResourceLocation sprite;
        if (!this.active) {
            sprite = SPRITE_BTN; // 禁用：中性底（不区分样式，一眼可读）
        } else {
            sprite = switch (style) {
                case PRIMARY -> hover ? SPRITE_PRIMARY_HOVER : SPRITE_PRIMARY;
                case GHOST -> SPRITE_GHOST;
                case CHIP -> selected ? SPRITE_CHIP_ON : SPRITE_CHIP;
                case NORMAL -> hover ? SPRITE_BTN_HOVER : SPRITE_BTN;
            };
        }
        graphics.blitSprite(sprite, this.getX(), this.getY(), this.getWidth(), this.getHeight());
        this.renderString(graphics, Minecraft.getInstance().font, textColor(hover));
    }

    private int textColor(boolean hover) {
        if (!this.active) return TXT_DISABLED;
        return switch (style) {
            case PRIMARY -> TXT_DARK;
            case GHOST -> hover ? TXT_HOVER : TXT_SUB;
            case CHIP -> selected ? TXT_GOLD : (hover ? TXT_HOVER : TXT_SUB);
            case NORMAL -> hover ? TXT_HOVER : TXT_MAIN;
        };
    }

    @Override
    public void renderString(GuiGraphics graphics, Font font, int color) {
        Component message = this.getMessage();
        int textWidth = font.width(message);
        int x = this.getX() + (this.getWidth() - textWidth) / 2;
        int y = this.getY() + (this.getHeight() - 8) / 2;
        graphics.drawString(font, message, x, y, color, false); // 无阴影
    }
}
