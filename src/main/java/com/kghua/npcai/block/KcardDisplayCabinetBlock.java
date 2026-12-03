package com.kghua.npcai.block;

import com.kghua.npcai.NpcAiMod;
import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.phys.BlockHitResult;
import org.jetbrains.annotations.Nullable;

/**
 * K卡展示柜方块（M5.5，模型来自 闪卡/kcard_display_cabinet.glb，烘焙数据
 * {@code assets/western_cowboy/kcard_cabinet.txt}，由 BE 渲染器 KcardCabinetRenderer 绘制）。
 *
 * 占地 1×1、高约 1.66 格；柜内四张罕见卡（yiduck/ultraman/tigger/minion 珠光面+炫彩背）。
 * 右键 → 打开 K 卡面板（与 /kcard 同链：服务端 KcardSummonService.openPanel → 网站只读回包
 * → 客户端 KcardBrowseScreen）。模型正面 = +z（玻璃门侧）——渲染与补命中的朝向换算
 * 一律用 θ = −toYRot（与网站方块的 180−toYRot 差 180°，勿照抄）。
 *
 * 命中范围保持默认 1×1×1 方块盒（不覆盖 getShape，同网站方块先例）；模型高出的一截
 * 由客户端 KcardCabinetClickHandler 补命中（准星射线与烘焙四边形求交）。
 *
 * <p>拆毁链路（10-06）不在本类覆写：1.21.1 原版 Block 无破坏 veto 覆写点，统一走 Fabric
 * {@code PlayerBlockBreakEvents}（仅管理员可拆 + 破坏后退款上报 + 断线补发），见
 * {@link CabinetBreakReporter}；防爆/防活塞在注册 properties（NpcAiMod.CABINET_PROPS）。
 */
public class KcardDisplayCabinetBlock extends BaseEntityBlock {
    public static final DirectionProperty FACING = HorizontalDirectionalBlock.FACING;

    public KcardDisplayCabinetBlock(Properties properties) {
        super(properties);
        this.registerDefaultState(this.stateDefinition.any().setValue(FACING, Direction.NORTH));
    }

    @Override
    protected MapCodec<? extends BaseEntityBlock> codec() {
        return simpleCodec(KcardDisplayCabinetBlock::new);
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<net.minecraft.world.level.block.Block, BlockState> builder) {
        builder.add(FACING);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext ctx) {
        // 与网站方块同款：正面朝向玩家（放置时玻璃门对着自己）。
        return this.defaultBlockState().setValue(FACING, ctx.getHorizontalDirection().getOpposite());
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new KcardDisplayCabinetBlockEntity(pos, state);
    }

    @Override
    @Nullable
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state,
                                                                  BlockEntityType<T> type) {
        // 仅服务端：每 20t 清过期展示位并广播（客户端渲染另按本地时钟判空，双保险）。
        if (level.isClientSide) return null;
        return createTickerHelper(type, NpcAiMod.KCARD_DISPLAY_CABINET_BE,
            KcardDisplayCabinetBlockEntity::serverTick);
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        // 柜体由 BE 渲染器 KcardCabinetRenderer 画烘焙四边形 → 方块本体 INVISIBLE。
        return RenderShape.INVISIBLE;
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos,
                                               Player player, BlockHitResult hitResult) {
        // 右键 → 打开 K 卡面板（与 /kcard 同链；openPanel 自带限速与「网站未连接」提示）。
        // 10-06：携带柜子位置——界面据此显示「展示柜」页签，网站补发该柜权威快照。
        if (!level.isClientSide && player instanceof net.minecraft.server.level.ServerPlayer sp) {
            com.cowboymod.kcard.KcardSummonService.openPanel(sp, pos.asLong());
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }
}
