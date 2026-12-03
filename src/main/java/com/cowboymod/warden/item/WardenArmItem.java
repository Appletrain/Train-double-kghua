package com.cowboymod.warden.item;

import com.cowboymod.warden.WardenArmForm;
import com.cowboymod.warden.WardenItems;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

import java.util.function.BiConsumer;

/**
 * 监守者的手臂：右键立即抬手攻击（无蓄力），击杀路径与列车杀手刀完全一致。
 *
 * 客户端：{@link #clientUse}（由 WardenClientInit 注入）做
 * {@code KnifeItem.getKnifeTarget} 4 格射线并发 C2S 包；
 * 服务端：{@code WardenArmAttackHandler} 校验 3 格距离、走 killPlayer(...KNIFE)，
 * 空挥也进冷却；监守者本人冷却按当前愤怒档位（15/10/7/7/3s），其他人拿到手臂固定 15s
 * （3.4.35 用户口径：任何人都能右键攻击），所有手臂共用一个组件 CD。
 */
public class WardenArmItem extends Item {
    /**
     * 客户端行为注入点。主类不能直接引用客户端类，否则专用服务器加载时会炸。
     * 默认空实现，客户端由 WardenClientInit 设为 WardenArmClient::onUse。
     */
    public static BiConsumer<Player, InteractionHand> clientUse = (player, hand) -> {};

    public WardenArmItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (level.isClientSide()) {
            clientUse.accept(player, hand);
            return InteractionResultHolder.sidedSuccess(stack, true);
        }
        // 服务端只负责收 C2S 包；本地不再做射线/改冷却，避免双路径。
        return InteractionResultHolder.pass(stack);
    }

    @Override
    public boolean canAttackBlock(BlockState state, Level level, BlockPos pos, Player player) {
        // 右键不打断方块
        return false;
    }

    /**
     * 形态标记（3.4.29）：服务端每 tick 按持有者刷新 {@link WardenItems#ARM_SPECIAL}。
     *
     * <p>放在 {@code inventoryTick} 而不是监守者主循环：非监守者/大厅玩家也要标记
     * （他们拿到的永远是特殊形态），而 {@code WardenServerTick} 只遍历监守者。
     * 这里每 tick 只对「背包里真有手臂」的玩家跑一次角色判定，开销可忽略；
     * 组件只在形态变化时写/删，不会每 tick 触发同步。
     */
    @Override
    public void inventoryTick(ItemStack stack, Level level, Entity entity, int slot, boolean selected) {
        if (level.isClientSide()) return;
        if (!(entity instanceof Player player)) return;
        boolean special = WardenArmForm.shouldUseSpecial(player);
        boolean marked = WardenItems.isArmSpecial(stack);
        if (special == marked) return;
        if (special) {
            stack.set(WardenItems.ARM_SPECIAL, Boolean.TRUE);
        } else {
            stack.remove(WardenItems.ARM_SPECIAL);
        }
    }
}
