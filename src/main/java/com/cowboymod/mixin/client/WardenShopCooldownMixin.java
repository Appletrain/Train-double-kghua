package com.cowboymod.mixin.client;

import com.cowboymod.warden.WardenConstants;
import com.cowboymod.warden.WardenItems;
import com.cowboymod.warden.WardenPlayerComponent;
import com.cowboymod.warden.shop.ArmShopEntry;
import com.cowboymod.warden.shop.DarknessShopEntry;
import com.cowboymod.warden.shop.RageShopEntry;
import com.cowboymod.warden.shop.ShriekerShopEntry;
import com.cowboymod.warden.shop.SonicBombShopEntry;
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
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * 商店格子统一冷却罩（12-14 重做，口径对齐 {@code SREPlayerShopComponent.tryBuy}）。
 *
 * <p>{@code tryBuy} 的购买门禁是 {@code player.getCooldowns().isOnCooldown(entry.stack().getItem())}，
 * 但监守者部分商品（怒火/尖啸体/声爆/手臂）的购买冷却写在 {@link WardenPlayerComponent}
 * 的结束时刻里。为了让「看到的冷却」与「实际能不能买」始终一致：
 * <ul>
 *   <li>深暗之域：直接用共享的 {@link TMMItems#BLACKOUT} 冷却比例（也是 canBuy 的唯一门禁）；</li>
 *   <li>怒火 / 尖啸体 / 声爆：用组件的剩余 tick ÷ 实际总时长；</li>
 *   <li>手臂：购买冷却（组件）与攻击冷却（物品）取更长的那个；</li>
 *   <li>其它商品（含连环杀手的刀/枪）：用格子物品自己的 {@code ItemCooldowns} 比例。</li>
 * </ul>
 * 耳朵（EarShopEntry）没有任何冷却来源，因此不会出现罩子。
 */
@Mixin(LimitedInventoryScreen.StoreItemWidget.class)
public abstract class WardenShopCooldownMixin {
    @Shadow @Final public LimitedInventoryScreen screen;
    @Shadow @Final public ShopEntry entry;
    @Shadow @Final public int index;

    @Inject(method = "renderWidget", at = @At("RETURN"))
    private void cowboy$drawShopCooldown(GuiGraphics graphics, int mouseX, int mouseY, float delta,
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

    @Unique
    private float cowboy$cooldownFraction(float delta) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null) return 0.0F;
        ShopEntry live = cowboy$liveEntry();
        ItemStack stack = live.stack();
        if (stack == null || stack.isEmpty()) return 0.0F;

        // 深暗之域 = 熄灯：canBuy 只看 BLACKOUT 冷却（含其它杀手熄灯写入的全局冷却）。
        if (live instanceof DarknessShopEntry) {
            return player.getCooldowns().getCooldownPercent(TMMItems.BLACKOUT, delta);
        }

        WardenPlayerComponent comp = WardenPlayerComponent.getOrNull(player);
        if (comp == null) {
            return player.getCooldowns().getCooldownPercent(stack.getItem(), delta);
        }
        long now = mc.level.getGameTime();
        if (live instanceof ArmShopEntry) {
            float buy = cowboy$fraction(comp.getArmBuyReadyAt() - now,
                    SREConfig.instance().knifeCooldown * 20);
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
        // 连环杀手的连环之刃/连环之枪、以及其它 SRE 商品：按格子物品自身冷却。
        return player.getCooldowns().getCooldownPercent(stack.getItem(), delta);
    }

    /** 商店每帧重建条目：widget 里存的是 ShopEntryDisplayItem 副本，按 index 取真实子类。 */
    @Unique
    private ShopEntry cowboy$liveEntry() {
        List<ShopEntry> live = this.screen.getShopEntries();
        if (this.index >= 0 && this.index < live.size()) return live.get(this.index);
        return this.entry;
    }

    @Unique
    private static float cowboy$fraction(long leftTicks, int totalTicks) {
        if (leftTicks <= 0L || totalTicks <= 0) return 0.0F;
        return Mth.clamp((float) leftTicks / (float) totalTicks, 0.0F, 1.0F);
    }
}
