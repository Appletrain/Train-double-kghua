package com.kghua.npcai;

import com.kghua.npcai.command.PlayNpcCommand;
import com.kghua.npcai.command.TallaiCommand;
import com.kghua.npcai.item.NpcAdminToolItem;
import com.kghua.npcai.mailbridge.NpcMailRequests;
import com.kghua.npcai.mailbridge.NpcMailRewards;
import com.kghua.npcai.network.NpcPayloads;
import com.kghua.npcai.player.PlayerPendingTracker;
import com.kghua.npcai.server.CerebellumService;
import com.kghua.npcai.server.ContributionRequests;
import com.kghua.npcai.server.DeathEventHandler;
import com.kghua.npcai.server.NpcAdminRequests;
import com.kghua.npcai.server.NpcFeedbackRequests;
import com.kghua.npcai.server.NpcInteractions;
import com.kghua.npcai.server.NpcLifecycle;
import com.kghua.npcai.webbridge.NpcWebRequests;
import java.util.UUID;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import org.slf4j.Logger;

public class NpcAiMod implements ModInitializer {
    public static final String MOD_ID = "western_cowboy";
    public static final Logger LOGGER = NpcAiLog.LOGGER;

    public static final Item NPC_ADMIN_TOOL = new NpcAdminToolItem();

    // 小脑榜方块：3×4 / 5×7 / 7×9 / 9×9，显示行数由方块高度决定
    // 屏障方块样式：地图上不染色、方块本体不可见（RenderShape.INVISIBLE），
    // noOcclusion 与屏障方块一致——贴邻的其他方块不会被透视/挖空面，保留可挖掘拆除
    private static final net.minecraft.world.level.block.state.BlockBehaviour.Properties BOARD_PROPS =
        net.minecraft.world.level.block.state.BlockBehaviour.Properties.of()
            .mapColor(net.minecraft.world.level.material.MapColor.NONE)
            .noOcclusion()
            .strength(1.8f)
            .requiresCorrectToolForDrops()
            .sound(net.minecraft.world.level.block.SoundType.STONE);
    public static final Block CEREBELLUM_BOARD_BLOCK = new com.kghua.npcai.block.CerebellumBoardBlock(BOARD_PROPS, 3, 4);
    public static final Block CEREBELLUM_BOARD_MEDIUM_BLOCK = new com.kghua.npcai.block.CerebellumBoardBlock(BOARD_PROPS, 5, 7);
    public static final Block CEREBELLUM_BOARD_LARGE_BLOCK = new com.kghua.npcai.block.CerebellumBoardBlock(BOARD_PROPS, 7, 9);
    public static final Block CEREBELLUM_BOARD_XL_BLOCK = new com.kghua.npcai.block.CerebellumBoardBlock(BOARD_PROPS, 9, 9);
    // 小脑榜 7×7 格式
    public static final Block CEREBELLUM_BOARD_7X7_BLOCK = new com.kghua.npcai.block.CerebellumBoardBlock(BOARD_PROPS, 7, 7);
    // 小脑榜副页（11-11 用户需求）：每个尺寸各一个「第二页」方块，格式与第一页完全一致；
    // 名单从同尺寸第一页最后一名的下一位接着排，序号连续，标题右侧显示「第二页」。
    public static final Block CEREBELLUM_BOARD_PAGE2_BLOCK =
        new com.kghua.npcai.block.CerebellumBoardBlock(BOARD_PROPS, 3, 4, "小脑榜", 1);
    public static final Block CEREBELLUM_BOARD_MEDIUM_PAGE2_BLOCK =
        new com.kghua.npcai.block.CerebellumBoardBlock(BOARD_PROPS, 5, 7, "小脑榜", 1);
    public static final Block CEREBELLUM_BOARD_LARGE_PAGE2_BLOCK =
        new com.kghua.npcai.block.CerebellumBoardBlock(BOARD_PROPS, 7, 9, "小脑榜", 1);
    public static final Block CEREBELLUM_BOARD_XL_PAGE2_BLOCK =
        new com.kghua.npcai.block.CerebellumBoardBlock(BOARD_PROPS, 9, 9, "小脑榜", 1);
    public static final Block CEREBELLUM_BOARD_7X7_PAGE2_BLOCK =
        new com.kghua.npcai.block.CerebellumBoardBlock(BOARD_PROPS, 7, 7, "小脑榜", 1);
    // 被脑榜方块（5×7，09-01）：标题 + 完整榜单（序号/玩家/被脑次数），与 5×7 小脑榜同显示机制，
    // 数据源 = 被脑次数排名（每日清空）。替代原可怜之人系列（最可怜/次可怜/也可怜 3 个方块，已删除）
    public static final Block CEREBELLUM_BOARD_BECEREBELLUMED_BLOCK =
        new com.kghua.npcai.block.CerebellumBoardBlock(BOARD_PROPS, 5, 7, "被脑榜");
    // 网站方块（09-09 改版）：1×1 静态方块，模型 = kg_WCLyy 皮肤头颅（64×64 皮肤贴图裁剪，
    // 乱码文字面板已移除——font 缺 CJK 字形导致方块显示乱码，改纯模型后无任何文字渲染）；
    // 右键 → 客户端弹「是否前往列车小网站」确认屏（S2C OpenWebsiteConfirmPacket）→ 确认后开系统浏览器。
    public static final Block WEBSITE_BLOCK = new com.kghua.npcai.block.CerebellumBoardBlock(BOARD_PROPS, 1, 1, "网站方块");
    // K卡展示柜（M5.5）：闪卡/kcard_display_cabinet.glb 烘焙的展示柜模型（占地 1×1、高约 1.66 格，
    // 柜内四张罕见卡：珠光卡面 + 炫彩卡背）。方块本体 INVISIBLE（BE 渲染器 KcardCabinetRenderer 画
    // 烘焙四边形）；碰撞/选中保持默认 1×1×1，模型伸出的一截由客户端 KcardCabinetClickHandler 补命中；
    // 右键 → 打开 K 卡面板（与 /kcard 同链，服务端 KcardSummonService.openPanel）。
    // 与榜单方块的差异：实心家具（mapColor WOOD/无 noOcclusion）、徒手可掉（不覆写战利品表）；
    // 10-06 展示柜重置追加：防爆（爆炸不走玩家破坏事件，否则租户剩余天数凭空蒸发）+
    // 防活塞推（活塞移动不触发破坏链路，会造成「柜没了租约还在」）+ 仅管理员可拆
    // （PlayerBlockBreakEvents.BEFORE，见 CabinetBreakReporter；破坏后自动上报退款）
    private static final net.minecraft.world.level.block.state.BlockBehaviour.Properties CABINET_PROPS =
        net.minecraft.world.level.block.state.BlockBehaviour.Properties.of()
            .mapColor(net.minecraft.world.level.material.MapColor.WOOD)
            .strength(1.5f)
            .explosionResistance(1200f)
            .pushReaction(net.minecraft.world.level.material.PushReaction.BLOCK)
            .sound(net.minecraft.world.level.block.SoundType.WOOD);
    public static final Block KCARD_DISPLAY_CABINET_BLOCK = new com.kghua.npcai.block.KcardDisplayCabinetBlock(CABINET_PROPS);
    public static final net.minecraft.world.level.block.entity.BlockEntityType<com.kghua.npcai.block.KcardDisplayCabinetBlockEntity> KCARD_DISPLAY_CABINET_BE =
        net.minecraft.world.level.block.entity.BlockEntityType.Builder.of(
            com.kghua.npcai.block.KcardDisplayCabinetBlockEntity::new, KCARD_DISPLAY_CABINET_BLOCK).build(null);
    // 模型 NPC（S3，批次四）：玩手机摸鱼.bbmodel 烘焙的动画人物（NpcModelData + NpcModelRenderer），
    // 占地 1×1、两格高、碰撞=模型核心体积（NpcModelBlock 覆写 getShape）；方块本体 INVISIBLE。
    // 放置/拆除仅 NPC 管理员（NpcModelBlockItem + NpcModelBlock.registerBreakGuard）；不限量；
    // 数据不随方块走——所有模型 NPC 共用 NpcDataManager 的单例数据（用户口径）。
    // 防爆/防活塞：与展示柜同理（爆炸/活塞不经过玩家破坏链路，防「人形被强制消失」纠纷）。
    private static final net.minecraft.world.level.block.state.BlockBehaviour.Properties NPC_MODEL_PROPS =
        net.minecraft.world.level.block.state.BlockBehaviour.Properties.of()
            .mapColor(net.minecraft.world.level.material.MapColor.NONE)
            .noOcclusion()
            .strength(1.5f)
            .explosionResistance(1200f)
            .pushReaction(net.minecraft.world.level.material.PushReaction.BLOCK)
            .sound(net.minecraft.world.level.block.SoundType.WOOD);
    public static final Block NPC_MODEL_BLOCK = new com.kghua.npcai.block.NpcModelBlock(NPC_MODEL_PROPS);
    /** 接待 NPC：同功能、独立模型（接待动画22s，Alex 体型），共享同一方块实体类型。 */
    public static final Block NPC_RECEPTION_BLOCK = new com.kghua.npcai.block.NpcReceptionBlock(NPC_MODEL_PROPS);
    public static final net.minecraft.world.level.block.entity.BlockEntityType<com.kghua.npcai.block.NpcModelBlockEntity> NPC_MODEL_BE =
        net.minecraft.world.level.block.entity.BlockEntityType.Builder.of(
            com.kghua.npcai.block.NpcModelBlockEntity::new, NPC_MODEL_BLOCK, NPC_RECEPTION_BLOCK).build(null);
    public static final net.minecraft.world.level.block.entity.BlockEntityType<com.kghua.npcai.block.CerebellumBoardBlockEntity> CEREBELLUM_BOARD_BE =
        net.minecraft.world.level.block.entity.BlockEntityType.Builder.of(
            com.kghua.npcai.block.CerebellumBoardBlockEntity::new,
            CEREBELLUM_BOARD_BLOCK, CEREBELLUM_BOARD_MEDIUM_BLOCK, CEREBELLUM_BOARD_LARGE_BLOCK,
            CEREBELLUM_BOARD_XL_BLOCK, CEREBELLUM_BOARD_7X7_BLOCK,
            CEREBELLUM_BOARD_PAGE2_BLOCK, CEREBELLUM_BOARD_MEDIUM_PAGE2_BLOCK,
            CEREBELLUM_BOARD_LARGE_PAGE2_BLOCK, CEREBELLUM_BOARD_XL_PAGE2_BLOCK,
            CEREBELLUM_BOARD_7X7_PAGE2_BLOCK,
            CEREBELLUM_BOARD_BECEREBELLUMED_BLOCK, WEBSITE_BLOCK).build(null);

    // 本模组专属创造栏（10-05）：原「管理员物品」栏里的 9 件物品全部迁到本栏，管理员栏不再放本模组物品。
    // 图标 = K卡展示柜；K卡本体等「不能直接拿」的物品不进栏（防白嫖，见 KcardMod）。
    public static final ResourceKey<CreativeModeTab> ITEM_GROUP = ResourceKey.create(
        Registries.CREATIVE_MODE_TAB, ResourceLocation.fromNamespaceAndPath(MOD_ID, "main"));

    @Override
    public void onInitialize() {
        LOGGER.info("NPC AI service initializing...");
        NpcPayloads.register();
        NpcContent.register();
        PlayerPendingTracker.registerEvents();

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            TallaiCommand.register(dispatcher);
            PlayNpcCommand.register(dispatcher);
        });
        NpcInteractions.register();
        NpcAdminRequests.register();
        NpcFeedbackRequests.register();
        NpcMailRequests.register();
        ContributionRequests.register();
        CerebellumService.register();
        NpcWebRequests.register();
        DeathEventHandler.register();
        // 测试角色（3.4.29）：NPC 管理端「测试设置」——窗口内按概率强制刷新角色，并与角色卡互通
        com.kghua.npcai.service.TestRoleService.register();
        // 战绩采集（3.2.5 / W4）：谋杀 + 职业轮选逐局记录，局终入磁盘队列上报（game.match）
        com.kghua.npcai.match.MatchRecorder.register();
        NpcLifecycle.register();
        LOGGER.info("NPC AI service initialized!");
    }

    /** 被小脑补偿发放结果（游戏内管理端与网站端 webbridge compensation.send 共用） */
    public record CompensationSendResult(boolean ok, boolean queued, String name, String message) {}

    public static boolean isNpcAdminOrOp(ServerPlayer player) {
        return NpcAdminRequests.isNpcAdminOrOp(player);
    }

    public static boolean isAiCommandAllowed(ServerPlayer player, String command) {
        return NpcInteractions.isAiCommandAllowed(player, command);
    }

    public static CompensationSendResult sendCompensation(MinecraftServer server, UUID targetUuid, int beCount) {
        return NpcMailRewards.sendCompensation(server, targetUuid, beCount);
    }

    public static CompensationSendResult sendCompensation(MinecraftServer server, UUID targetUuid, int beCount,
                                                           String operationId) {
        return NpcMailRewards.sendCompensation(server, targetUuid, beCount, operationId);
    }

    public static void checkAutoCompensation(MinecraftServer server, UUID uuid) {
        NpcMailRewards.checkAutoCompensation(server, uuid);
    }

    public static String buildRewardSummary(int[] cards, int lottery) {
        return NpcMailRewards.buildRewardSummary(cards, lottery);
    }

    public static void grantReward(ServerPlayer player, int[] cards, int lottery) {
        NpcMailRewards.grantReward(player, cards, lottery);
    }

    public static void sendRewardMail(MinecraftServer server, String playerName, String title, String content) {
        NpcMailRewards.sendRewardMail(server, playerName, title, content);
    }

    public static void sendRewardMail(MinecraftServer server, String playerName, String title, String content, int kcoins) {
        NpcMailRewards.sendRewardMail(server, playerName, title, content, kcoins);
    }

    public static boolean sendRewardMail(MinecraftServer server, String playerName, String title,
                                         String content, int kcoins, String operationId) {
        return NpcMailRewards.sendRewardMail(server, playerName, title, content, kcoins, operationId);
    }

    public static boolean sendRewardMail(MinecraftServer server, UUID authorUuid, String playerName, String title,
                                         String content, int kcoins, String operationId) {
        return NpcMailRewards.sendRewardMail(server, authorUuid, playerName, title, content, kcoins, operationId);
    }

    public static void openAdminScreen(ServerPlayer player, net.minecraft.core.BlockPos pos) {
        NpcAdminRequests.openAdminScreen(player, pos);
    }
}
