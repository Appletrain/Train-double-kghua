package com.kghua.npcai.block;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.DirectionProperty;

/**
 * 小脑榜方块（含可怜之人系列 / 网站方块）。
 * 固定显示尺寸（不拼接）：
 * - 3×4 / 5×7 / 7×9 / 9×9 / 7×7，显示行数由方块高度决定（标题+表头+数据行占满整块高度）
 * - 可怜之人系列（5×2）：标题 + 被脑次数排名玩家单行（最可怜/次可怜/也可怜）
 * - 网站方块（1×1，09-09 改版）：纯静态模型（皮肤头颅），无文字渲染
 * 小脑榜从方块（顶部中间）开始，标题在最顶端往下顺延。
 * 方块本体默认屏障方块样式（世界内不可见，只显示文字屏幕）；网站方块（09-14 改版：整个 GLB 场景
 * 由方块的 BE 渲染器 WebsiteSceneRenderer 绘制）同样 INVISIBLE。均保留可挖掘拆除。
 *
 * 网站方块命中范围保持默认 1×1×1 方块盒（不覆盖 getShape）：碰撞、选中轮廓与改版前一致。
 * 模型 1:1 真实比例会伸出格子，伸出的部分由客户端 WebsiteBlockClickHandler 补命中
 * （准星没选中任何方块时，用眼睛射线与烘焙四边形求交）→ 点模型任意处都能跳转。
 */
public class CerebellumBoardBlock extends BaseEntityBlock {
    public static final DirectionProperty FACING = HorizontalDirectionalBlock.FACING;

    public final int width;
    public final int height;
    /** 方块标题：小脑榜 或 可怜之人系列（最可怜之人/次可怜之人/也可怜之人），渲染器按标题切换数据源 */
    public final String title;
    /**
     * 小脑榜分页（11-11 新增）：0 = 第一页，1 = 第二页（副页）。
     *
     * <p>副页与同尺寸第一页逐项一致（宽高、列宽、字号、行数），只是名单从第一页最后一名的
     * <b>下一位</b>接着排，序号继续累加，标题行最右侧显示「第二页」。第一页方块也补「第一页」。
     * 不把页码写进 {@link #title}——渲染器按标题精确匹配切数据源（"小脑榜"/"被脑榜"），
     * 标题一变就会被当成可怜之人分支。
     */
    public final int page;

    public CerebellumBoardBlock(Properties properties, int width, int height) {
        this(properties, width, height, "小脑榜", 0);
    }

    public CerebellumBoardBlock(Properties properties, int width, int height, String title) {
        this(properties, width, height, title, 0);
    }

    public CerebellumBoardBlock(Properties properties, int width, int height, String title, int page) {
        super(properties);
        this.width = width;
        this.height = height;
        this.title = title;
        this.page = page;
        this.registerDefaultState(this.stateDefinition.any().setValue(FACING, Direction.NORTH));
    }

    @Override
    protected MapCodec<? extends BaseEntityBlock> codec() {
        return simpleCodec(p -> new CerebellumBoardBlock(p, 3, 4));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext ctx) {
        return this.defaultBlockState().setValue(FACING, ctx.getHorizontalDirection().getOpposite());
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new CerebellumBoardBlockEntity(pos, state);
    }

    @Override
    public RenderShape getRenderShape(BlockState state) {
        // 网站方块（09-14 改版）：场景模型由 BE 渲染器 WebsiteSceneRenderer 画（烘焙的四边形数据），
        // 不再走 blockstate 静态模型 → INVISIBLE；其余小脑榜/被脑榜同理只显示文字屏幕。
        return RenderShape.INVISIBLE;
    }

    @Override
    protected net.minecraft.world.InteractionResult useWithoutItem(
            net.minecraft.world.level.block.state.BlockState state, net.minecraft.world.level.Level level,
            net.minecraft.core.BlockPos pos, net.minecraft.world.entity.player.Player player,
            net.minecraft.world.phys.BlockHitResult hitResult) {
        // 网站方块（09-09 需求 4）：右键弹「是否前往列车小网站」确认屏（S2C），确认后客户端开浏览器。
        // 其余小脑榜/被脑榜方块保持无交互（PASS）。
        if (!"网站方块".equals(this.title)) return net.minecraft.world.InteractionResult.PASS;
        if (!level.isClientSide && player instanceof net.minecraft.server.level.ServerPlayer sp) {
            net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(sp,
                new com.kghua.npcai.network.OpenWebsiteConfirmPacket());
        }
        return net.minecraft.world.InteractionResult.SUCCESS;
    }
}
