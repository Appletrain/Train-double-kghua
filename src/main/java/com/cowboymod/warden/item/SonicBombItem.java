package com.cowboymod.warden.item;

import com.cowboymod.WesternCowboyComponent;
import com.cowboymod.warden.WardenConstants;
import com.cowboymod.warden.WardenSonicBombService;
import io.wifi.starrailexpress.api.ChargeableItem;
import io.wifi.starrailexpress.cca.SREGameWorldComponent;
import net.minecraft.ChatFormatting;
import org.agmas.noellesroles.init.ModEffects;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

import java.util.List;
import java.util.Locale;

/**
 * 幽匿声爆（3.4.45）：右键蓄力、松开释放音波。
 *
 * <p>生命周期说明（1.21.1 实证）：{@code completeUsingItem()} 在 use duration 归零时走
 * {@code finishUsingItem()}，<b>不会</b>调 {@code releaseUsing()}；只有玩家松手触发的
 * {@code releaseUsingItem()} 才会。为了让「5s 上限」只做数值截断、开火永远只走一个入口，
 * 这里把 {@link #getUseDuration} 设成弓同款的 72000t —— 玩家不可能按到自动完成，
 * 按住 5s 以上也仍是 15 格。
 *
 * <p>蓄力音效原地外放（3.4.49 起本人与附近玩家都能听见）：音量 1.0 → 声源处最大声，
 * 随距离线性衰减，<b>16 格外完全听不见</b>（MC 线性衰减的可听距离 = 音量 × 16 格，
 * 服务端也只把声音包发给 16 格内的玩家；见
 * {@link WardenConstants#SONIC_BOMB_CHARGE_VOLUME}）。释放音效由
 * {@link WardenSonicBombService} 原地外放。物品在释放后消耗 1 个。
 */
public class SonicBombItem extends Item implements ChargeableItem {
    public SonicBombItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (!level.isClientSide() && player instanceof ServerPlayer sp) {
            SREGameWorldComponent game = SREGameWorldComponent.KEY.maybeGet(level).orElse(null);
            if (game == null || !game.isRunning() || WesternCowboyComponent.isSafeTime(sp)
                    || sp.hasEffect(ModEffects.USED_BANED)) {
                return InteractionResultHolder.fail(stack);
            }
        }
        player.startUsingItem(hand);
        if (!level.isClientSide() && player instanceof ServerPlayer) {
            // 原地外放（含本人）：音量 1.0 → 16 格线性衰减到 0（3.4.49）
            level.playSound(null, player.getX(), player.getY(), player.getZ(),
                    SoundEvents.WARDEN_SONIC_CHARGE, SoundSource.PLAYERS,
                    WardenConstants.SONIC_BOMB_CHARGE_VOLUME, 1.0F);
        }
        return InteractionResultHolder.consume(stack);
    }

    @Override
    public int getUseDuration(ItemStack stack, LivingEntity entity) {
        return WardenConstants.SONIC_BOMB_USE_DURATION;
    }

    // 用 SRE 原生蓄力条（与杀手举刀同款）；100t = 5s 满，百分比由音波射程同一套常量决定。
    @Override
    public int getMaxChargeTime(ItemStack stack, Player player) {
        return WardenConstants.SONIC_BOMB_MAX_CHARGE_TICKS;
    }

    @Override
    public float getChargePercentage(ItemStack stack, Player player, int ticksUsingItem) {
        return Math.min(1.0F, ticksUsingItem / (float) WardenConstants.SONIC_BOMB_MAX_CHARGE_TICKS);
    }

    @Override
    public float getMaxStamina(ItemStack stack, Player player) {
        return WardenConstants.SONIC_BOMB_MAX_CHARGE_TICKS;
    }

    @Override
    public void releaseUsing(ItemStack stack, Level level, LivingEntity entity, int timeLeft) {
        if (level.isClientSide()) return;
        if (!(entity instanceof ServerPlayer player)) return;
        if (stack.isEmpty() || !player.isAlive() || player.isSpectator()) return;
        SREGameWorldComponent game = SREGameWorldComponent.KEY.maybeGet(level).orElse(null);
        if (game == null || !game.isRunning() || WesternCowboyComponent.isSafeTime(player)
                || player.hasEffect(ModEffects.USED_BANED)) {
            return;
        }

        int elapsed = getUseDuration(stack, entity) - timeLeft;
        double distance = WardenSonicBombService.chargeDistance(elapsed);
        int hits = WardenSonicBombService.fire(player, distance);
        stack.shrink(1);

        player.displayClientMessage(Component.translatable(
                "message.western_cowboy.warden.sonic_bomb.hits", hits), true);
    }

    /** 蓄力中的提示音与 action bar（仅服务端、仅正在使用的那一份物品）。 */
    @Override
    public void inventoryTick(ItemStack stack, Level level, Entity entity, int slot, boolean selected) {
        if (level.isClientSide()) return;
        if (!(entity instanceof ServerPlayer player)) return;
        if (!player.isUsingItem() || player.getUseItem() != stack) return;

        int elapsed = player.getTicksUsingItem();
        if (elapsed == 40 || elapsed == 80 || elapsed == 100) {
            float pitch = elapsed == 40 ? 1.15F : elapsed == 80 ? 1.3F : 1.6F;
            // 与起手一致：原地外放，16 格内随距离衰减（3.4.49）
            level.playSound(null, player.getX(), player.getY(), player.getZ(),
                    SoundEvents.WARDEN_SONIC_CHARGE, SoundSource.PLAYERS,
                    WardenConstants.SONIC_BOMB_CHARGE_VOLUME, pitch);
        }

        // 蓄力进度改由 SRE 原生 ChargeableItem 进度条显示；这里不再发任何
        // “蓄力 X 秒 / 射程 Y 格”文字。距离数值由客户端 WardenClientInit 画在进度条上方。
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context,
                                List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.translatable("item.western_cowboy.warden_sonic_bomb.tooltip")
                .withStyle(ChatFormatting.GRAY));
    }

    @Override
    public boolean canAttackBlock(BlockState state, Level level, BlockPos pos, Player player) {
        // 右键不打断方块（与手臂一致）
        return false;
    }
}
