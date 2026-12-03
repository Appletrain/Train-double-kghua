package com.cowboymod.kcard;

import com.cowboymod.kcard.network.KcardOpenDisplayS2C;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;

import java.util.List;

/**
 * 传说K卡投影纪念品。单物品 + {@link KcardVariant} 组件表达 252 种变体。
 *
 * <p>定位（用户拍板）：网站是唯一账本，本物品只是投影纪念——不扣网站持有、不可存回、
 * 无经济价值、可自由赠送/摆放。名称与提示文案都围绕这一定位写，防止玩家误会成资产。
 */
public class KcardItem extends Item {
    public KcardItem() {
        super(new Item.Properties()
            .stacksTo(16)
            .rarity(Rarity.EPIC)
            .fireResistant());
    }

    /**
     * 右键手持卡片 → 音效 + S2C 打开展示界面（服务端发起；客户端不做预测，避免回包二次 setScreen 清掉旋转状态）。
     * 裸卡（无变体组件）不响应，只给动作栏提示。
     */
    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (!level.isClientSide && player instanceof ServerPlayer sp) {
            KcardVariant v = KcardComponents.variantOf(stack);
            if (v != null) {
                sp.playNotifySound(SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.MASTER, 0.7f, 1.4f);
                ServerPlayNetworking.send(sp, new KcardOpenDisplayS2C(v));
            } else {
                sp.displayClientMessage(Component.literal(
                    "这张 K 卡没有变体信息（缺少 western_cowboy:kcard_variant 组件）"), true);
            }
        }
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide());
    }

    @Override
    public Component getName(ItemStack stack) {
        KcardVariant v = KcardComponents.variantOf(stack);
        if (v == null) return super.getName(stack); // 裸卡：走 lang 兜底名
        String fx = KcardCatalog.fxLabel(v.fx());
        return Component.empty()
            .append(Component.literal(KcardCatalog.title(v.cardId())).withStyle(ChatFormatting.GOLD))
            .append(Component.literal(" · " + KcardCatalog.finishLabel(v.finish())
                + " · " + KcardCatalog.backLabel(v.back())
                + (fx.isEmpty() ? "" : " · " + fx)).withStyle(ChatFormatting.GRAY));
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tips, TooltipFlag flag) {
        KcardVariant v = KcardComponents.variantOf(stack);
        if (v != null) {
            tips.add(Component.literal("传说纪念卡 · 投影自列车小网站").withStyle(ChatFormatting.GRAY));
        } else {
            tips.add(Component.literal("传说纪念卡（未指定变体）").withStyle(ChatFormatting.GRAY));
        }
        tips.add(Component.literal("无经济价值，不可回收，可自由赠送。").withStyle(ChatFormatting.DARK_GRAY));
    }
}
