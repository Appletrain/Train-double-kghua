package com.cowboymod.mixin.client;

import com.cowboymod.warden.WardenConstants;
import com.cowboymod.warden.WardenItems;
import com.cowboymod.warden.WardenPlayerComponent;
import com.cowboymod.warden.shop.ArmShopEntry;
import com.cowboymod.warden.shop.DarknessShopEntry;
import com.cowboymod.warden.shop.SonicBombShopEntry;
import com.cowboymod.warden.shop.RageShopEntry;
import com.cowboymod.warden.shop.ShriekerShopEntry;
import io.wifi.starrailexpress.SREConfig;
import io.wifi.starrailexpress.client.gui.screen.ingame.LimitedInventoryScreen;
import io.wifi.starrailexpress.index.TMMItems;
import io.wifi.starrailexpress.util.ShopEntry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.util.Mth;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * 3.4.37：在商店格子上画购买冷却进度（原版物品冷却同款由下往上收缩的罩子）。
 *
 * <p>用户口径：「商店购买的cd也要像手雷购买cd一样展示出来，有一个cd的进度能看见」。
 * SRE 的 {@code StoreItemWidget} 自己不画冷却，这里在 {@code renderWidget} 返回后补一层：
 * <ul>
 *   <li>深暗怒火 / 幽匿尖啸体 / 幽匿声爆 / 监守者的手臂：冷却写在监守者组件里
 *       （{@code rageReadyAt / shriekerReadyAt / armBuyReadyAt}，已同步给本人），
 *       用「剩余 tick ÷ 本次总时长」算比例；</li>
 *   <li>深暗之域：完全等同杀手熄灯，直接用 {@link TMMItems#BLACKOUT} 的冷却比例
 *       （任一杀手熄灯都会写这个冷却，所以别人熄灯后自己的图标也会立刻显示 CD）；</li>
 *   <li>手臂额外叠加原版物品冷却（攻击冷却与购买冷却共用同一把手臂，取更长的那个显示）。</li>
 * </ul>
 * 悬停剩余秒数见 {@code WardenShopTooltips}。
 */
@Mixin(LimitedInventoryScreen.StoreItemWidget.class)
public abstract class WardenShopCooldownMixin {
    @Shadow @Final public LimitedInventoryScreen screen;
    @Shadow @Final public ShopEntry entry;
    @Shadow @Final public int index;

    @Inject(method = "renderWidget", at = @At("RETURN"))
    private void cowboy$drawPurchaseCooldown(GuiGraphics graphics, int mouseX, int mouseY, float delta,
                                             CallbackInfo ci) {
        float fraction = cowboy$cooldownFraction(delta);
        if (fraction <= 0.0F) return;
        AbstractWidget widget = (AbstractWidget) (Object) this;
        int x = widget.getX();
        int y = widget.getY();
        // 与 Gui.renderItemHotbar 的物品冷却罩完全一致：从下往上填充半透明层。
        int top = y + Mth.floor(16.0F * (1.0F - fraction));
        int bottom = top + Mth.ceil(16.0F * fraction);
        graphics.fill(RenderType.guiOverlay(), x, top, x + 16, bottom, Integer.MAX_VALUE);
    }

    /** 商店每帧重建条目：widget 里存的是 ShopEntryDisplayItem 副本，必须按 index 取真实子类。 */
    @Unique
    private ShopEntry cowboy$liveEntry() {
        List<ShopEntry> live = this.screen.getShopEntries();
        if (this.index >= 0 && this.index < live.size()) return live.get(this.index);
        return this.entry;
    }

    @Unique
    private float cowboy$cooldownFraction(float delta) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null) return 0.0F;
        ShopEntry live = cowboy$liveEntry();

        // 深暗之域 = 熄灯：冷却完全由共享的 BLACKOUT 冷却决定（谁熄灯都算）。
        if (live instanceof DarknessShopEntry) {
            return player.getCooldowns().getCooldownPercent(TMMItems.BLACKOUT, delta);
        }

        WardenPlayerComponent comp = WardenPlayerComponent.getOrNull(player);
        if (comp == null) return 0.0F;
        long now = mc.level.getGameTime();

        if (live instanceof ArmShopEntry) {
            float buy = cowboy$fraction(comp.getArmBuyReadyAt() - now,
                    SREConfig.instance().knifeCooldown * 20);
            // 攻击冷却写在原版物品冷却上（WardenArmAttackHandler），与购买冷却无关；取更长的显示。
            float attack = player.getCooldowns().getCooldownPercent(WardenItems.WARDEN_ARM, delta);
            return Math.max(buy, attack);
        }
        if (live instanceof RageShopEntry) {
            return cowboy$fraction(comp.getRageReadyAt() - now,
                    SREConfig.instance().psychoModeCooldown * 20);
        }
        if (live instanceof ShriekerShopEntry) {
            return cowboy$fraction(comp.getShriekerReadyAt() - now,
                    WardenConstants.SHRIEKER_BUY_COOLDOWN_TICKS);
        }
        if (live instanceof SonicBombShopEntry) {
            return cowboy$fraction(comp.getSonicBombReadyAt() - now,
                    WardenConstants.SONIC_BOMB_BUY_COOLDOWN_TICKS);
        }
        return 0.0F;
    }

    @Unique
    private static float cowboy$fraction(long leftTicks, int totalTicks) {
        if (leftTicks <= 0L || totalTicks <= 0) return 0.0F;
        return Mth.clamp((float) leftTicks / (float) totalTicks, 0.0F, 1.0F);
    }
}
