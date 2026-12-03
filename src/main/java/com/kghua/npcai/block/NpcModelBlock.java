package com.kghua.npcai.block;

import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import com.kghua.npcai.data.NpcAdminStorage;
import com.kghua.npcai.data.NpcModelData;
import com.mojang.serialization.MapCodec;

/**
 * 模型 NPC 方块（S3，批次四）：玩手机摸鱼.bbmodel 烘焙的动画人物（数据 NpcModelData +
 * 渲染 NpcModelRenderer），占地 1×1、两格高，模型正面 −z 朝放置者（与网站方块同约定）。
 *
 * <p>放置：只有 NPC 管理员能放（{@link NpcModelBlockItem#useOn} 服务端权威校验，不限量）；
 * 拆除：只有 NPC 管理员能拆（本类 {@link #registerBreakGuard()}，Fabric 破坏 veto，
 * 1.21.1 无 Block 覆写点——先例 CabinetBreakReporter）。「所有模型 NPC 共用一份数据」
 * （NpcDataManager 单例）→ 拆除方块不触碰任何数据。
 *
 * <p>碰撞/命中形状 = 模型核心体积 {@code (3,0,3,13,30,13)}（0.63×0.63、高 1.875，覆盖
 * 躯干+腿；动画伸出的四肢/手机在形状外，由客户端 NpcModelClickHandler 补命中兜底——
 * 动画四肢伸出选中盒之外时也能右键开面板）。
 */
public class NpcModelBlock extends BaseEntityBlock {
    public static final DirectionProperty FACING = HorizontalDirectionalBlock.FACING;

    /** 核心碰撞盒（16 制：3..13 × 0..30 × 3..13；越格高度有栅栏 1.5 先例）。 */
    private static final VoxelShape SHAPE = box(3.0, 0.0, 3.0, 13.0, 30.0, 13.0);

    public NpcModelBlock(Properties properties) {
        super(properties);
        this.registerDefaultState(this.stateDefinition.any().setValue(FACING, Direction.NORTH));
    }

    @Override
    protected MapCodec<? extends BaseEntityBlock> codec() {
        return simpleCodec(NpcModelBlock::new);
    }

    /** 该方块渲染的烘焙模型（默认「玩手机」；接待 NPC 子类覆盖为专属模型）。 */
    public NpcModelData.Model model() {
        return NpcModelData.get();
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<net.minecraft.world.level.block.Block, BlockState> builder) {
        builder.add(FACING);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext ctx) {
        // 正面（−z）朝向放置者（同网站方块/展示柜：放置时看着你）。
        return this.defaultBlockState().setValue(FACING, ctx.getHorizontalDirection().getOpposite());
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new NpcModelBlockEntity(pos, state);
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        // 方块本体不可见：BE 渲染器 NpcModelRenderer 画烘焙四边形动画人物。
        return RenderShape.INVISIBLE;
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext ctx) {
        return SHAPE;
    }

    @Override
    protected VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext ctx) {
        return SHAPE;
    }

    @Override
    protected net.minecraft.world.InteractionResult useWithoutItem(BlockState state, net.minecraft.world.level.Level level,
                                                                 BlockPos pos, net.minecraft.world.entity.player.Player player,
                                                                 net.minecraft.world.phys.BlockHitResult hitResult) {
        // 右键模型 → 统一分发（手杖+管理员=管理端；手杖+非管理员=提示；其余=用户面板）。
        // 1.21.1 引擎分派：空手与「持非方块物品」都经 useWithoutItem（潜行持物让位原版放置），
        // 动画四肢/手机伸出选中盒的部分由客户端 NpcModelClickHandler 补命中走 NpcInteractC2S
        // ——两条来路在服务端 NpcPanelService.dispatch 收敛。
        if (!level.isClientSide && player instanceof net.minecraft.server.level.ServerPlayer sp) {
            com.kghua.npcai.service.NpcPanelService.dispatch(sp, pos);
        }
        return net.minecraft.world.InteractionResult.sidedSuccess(level.isClientSide);
    }

    /**
     * 拆除门闸（NpcAiMod.onInitialize 调用一次）：仅 NPC 管理员可拆。
     * 非管理员返回 false = Fabric 标准破坏 veto（removeBlock 不会发生）。
     */
    public static void registerBreakGuard() {
        PlayerBlockBreakEvents.BEFORE.register((world, player, pos, state, entity) -> {
            if (!(state.getBlock() instanceof NpcModelBlock)) return true;   // 非模型 NPC：不插手
            if (NpcAdminStorage.isAdmin(player.getUUID())) return true;
            if (player instanceof ServerPlayer sp) {
                sp.displayClientMessage(Component.literal("§c您不是NPC管理员，无法拆除模型NPC！"), true);
            }
            return false;
        });
    }
}
