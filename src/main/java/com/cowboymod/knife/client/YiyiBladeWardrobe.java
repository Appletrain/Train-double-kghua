package com.cowboymod.knife.client;

import com.cowboymod.knife.YiyiBlade;
import com.habitrain.lottery.api.bridge.LotteryPublicQueryAndSkinApi;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import java.util.Optional;

/** Separately loaded after checking that the wardrobe host is present. */
public final class YiyiBladeWardrobe {
    private static final ResourceLocation BLADE =
            ResourceLocation.fromNamespaceAndPath("habitrain_lottery", YiyiBlade.ENTRY);

    private YiyiBladeWardrobe() {}

    public static void register() {
        LotteryPublicQueryAndSkinApi.registerWardrobeActionWidget(context ->
                BLADE.equals(context.selectedSkinId()) ? Optional.of(new ActionButton()) : Optional.empty());
    }

    private static Component label(boolean enabled) {
        return Component.translatable(enabled ? "cowboy.yiyi.action.on" : "cowboy.yiyi.action.off");
    }

    private static final class ActionButton extends Button {
        private boolean enabled = true;

        ActionButton() {
            super(0, 0, 80, 20, label(true),
                    button -> YiyiBladeActionClient.sendToggle(!YiyiBladeActionClient.localEnabled()),
                    DEFAULT_NARRATION);
        }

        @Override
        protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            // Reflect server acknowledgements without rebuilding the screen or assuming success on click.
            boolean current = YiyiBladeActionClient.localEnabled();
            if (enabled != current) {
                enabled = current;
                setMessage(label(enabled));
            }
            super.renderWidget(graphics, mouseX, mouseY, partialTick);
        }
    }
}
