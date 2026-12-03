package com.cowboymod.mixin.client;

import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * 把 {@link Screen#addRenderableWidget}（{@code protected}）暴露给 mod 的 mixin 包（3.4.88）。
 *
 * <p>为一一刃在<b>上游皮肤柜</b>里加「动作开 / 动作关」按钮用：
 * {@code SkinWardrobeScreen} 是别的 mod 的 final 类，我们的 mixin 不能继承它，
 * 也就调不到 {@code protected} 的 {@code addRenderableWidget}。
 *
 * <p>泛型擦除后的签名是 {@code (GuiEventListener)GuiEventListener}——invoker 必须按这个写，
 * 否则 mixin 找不到目标方法。
 */
@Mixin(Screen.class)
public interface ScreenWidgetInvoker {

    @Invoker("addRenderableWidget")
    GuiEventListener cowboy$addRenderableWidget(GuiEventListener widget);
}
