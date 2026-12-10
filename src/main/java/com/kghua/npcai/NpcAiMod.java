package com.kghua.npcai;

import com.habitrain.core.api.MatchRestStateApi;

import com.kghua.npcai.command.PlayNpcCommand;
import com.kghua.npcai.command.TallaiCommand;
import com.kghua.npcai.data.*;
import com.kghua.npcai.server.DeathEventHandler;
import com.kghua.npcai.server.TitleManager;
import com.kghua.npcai.mailbridge.MailBridge;
import com.kghua.npcai.server.config.ConfigFileManager;
import com.kghua.npcai.server.config.NpcAiServerConfig;
import com.kghua.npcai.webbridge.OfflineUuid;
import com.kghua.npcai.webbridge.WebBridge;
import io.wifi.starrailexpress.progression.ProgressionDataManager;
import io.wifi.starrailexpress.progression.ProgressionState;
import io.wifi.starrailexpress.event.OnPlayerDeath;
import io.wifi.starrailexpress.event.OnPlayerKilledPlayer;
import net.minecraft.commands.CommandSourceStack;
import com.kghua.npcai.item.NpcAdminToolItem;
import com.kghua.npcai.network.*;
import com.kghua.npcai.player.PlayerPendingTracker;
import com.kghua.npcai.service.PendingTradeQueue;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.Registry;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.ChatFormatting;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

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

        registerPayloadTypes();

        // 注册自定义指令参数类型（10-03 修复：不注册会在玩家进服同步指令树时抛
        // Unrecognized argument type → 玩家被踢「无效的玩家数据」）
        com.kghua.npcai.command.NpcNameArgumentType.register();

        Registry.register(
            BuiltInRegistries.ITEM,
            ResourceLocation.fromNamespaceAndPath(MOD_ID, "npc_admin_tool"),
            NPC_ADMIN_TOOL
        );

        Registry.register(BuiltInRegistries.BLOCK, ResourceLocation.fromNamespaceAndPath(MOD_ID, "cerebellum_board"), CEREBELLUM_BOARD_BLOCK);
        Registry.register(BuiltInRegistries.ITEM, ResourceLocation.fromNamespaceAndPath(MOD_ID, "cerebellum_board"),
            new net.minecraft.world.item.BlockItem(CEREBELLUM_BOARD_BLOCK, new net.minecraft.world.item.Item.Properties()));
        Registry.register(BuiltInRegistries.BLOCK, ResourceLocation.fromNamespaceAndPath(MOD_ID, "cerebellum_board_medium"), CEREBELLUM_BOARD_MEDIUM_BLOCK);
        Registry.register(BuiltInRegistries.ITEM, ResourceLocation.fromNamespaceAndPath(MOD_ID, "cerebellum_board_medium"),
            new net.minecraft.world.item.BlockItem(CEREBELLUM_BOARD_MEDIUM_BLOCK, new net.minecraft.world.item.Item.Properties()));
        Registry.register(BuiltInRegistries.BLOCK, ResourceLocation.fromNamespaceAndPath(MOD_ID, "cerebellum_board_large"), CEREBELLUM_BOARD_LARGE_BLOCK);
        Registry.register(BuiltInRegistries.ITEM, ResourceLocation.fromNamespaceAndPath(MOD_ID, "cerebellum_board_large"),
            new net.minecraft.world.item.BlockItem(CEREBELLUM_BOARD_LARGE_BLOCK, new net.minecraft.world.item.Item.Properties()));
        Registry.register(BuiltInRegistries.BLOCK, ResourceLocation.fromNamespaceAndPath(MOD_ID, "cerebellum_board_xl"), CEREBELLUM_BOARD_XL_BLOCK);
        Registry.register(BuiltInRegistries.ITEM, ResourceLocation.fromNamespaceAndPath(MOD_ID, "cerebellum_board_xl"),
            new net.minecraft.world.item.BlockItem(CEREBELLUM_BOARD_XL_BLOCK, new net.minecraft.world.item.Item.Properties()));
        Registry.register(BuiltInRegistries.BLOCK, ResourceLocation.fromNamespaceAndPath(MOD_ID, "cerebellum_board_7x7"), CEREBELLUM_BOARD_7X7_BLOCK);
        Registry.register(BuiltInRegistries.ITEM, ResourceLocation.fromNamespaceAndPath(MOD_ID, "cerebellum_board_7x7"),
            new net.minecraft.world.item.BlockItem(CEREBELLUM_BOARD_7X7_BLOCK, new net.minecraft.world.item.Item.Properties()));
        // 小脑榜副页（11-11）：5 个尺寸的第二页方块
        Registry.register(BuiltInRegistries.BLOCK, ResourceLocation.fromNamespaceAndPath(MOD_ID, "cerebellum_board_page2"), CEREBELLUM_BOARD_PAGE2_BLOCK);
        Registry.register(BuiltInRegistries.ITEM, ResourceLocation.fromNamespaceAndPath(MOD_ID, "cerebellum_board_page2"),
            new net.minecraft.world.item.BlockItem(CEREBELLUM_BOARD_PAGE2_BLOCK, new net.minecraft.world.item.Item.Properties()));
        Registry.register(BuiltInRegistries.BLOCK, ResourceLocation.fromNamespaceAndPath(MOD_ID, "cerebellum_board_medium_page2"), CEREBELLUM_BOARD_MEDIUM_PAGE2_BLOCK);
        Registry.register(BuiltInRegistries.ITEM, ResourceLocation.fromNamespaceAndPath(MOD_ID, "cerebellum_board_medium_page2"),
            new net.minecraft.world.item.BlockItem(CEREBELLUM_BOARD_MEDIUM_PAGE2_BLOCK, new net.minecraft.world.item.Item.Properties()));
        Registry.register(BuiltInRegistries.BLOCK, ResourceLocation.fromNamespaceAndPath(MOD_ID, "cerebellum_board_large_page2"), CEREBELLUM_BOARD_LARGE_PAGE2_BLOCK);
        Registry.register(BuiltInRegistries.ITEM, ResourceLocation.fromNamespaceAndPath(MOD_ID, "cerebellum_board_large_page2"),
            new net.minecraft.world.item.BlockItem(CEREBELLUM_BOARD_LARGE_PAGE2_BLOCK, new net.minecraft.world.item.Item.Properties()));
        Registry.register(BuiltInRegistries.BLOCK, ResourceLocation.fromNamespaceAndPath(MOD_ID, "cerebellum_board_xl_page2"), CEREBELLUM_BOARD_XL_PAGE2_BLOCK);
        Registry.register(BuiltInRegistries.ITEM, ResourceLocation.fromNamespaceAndPath(MOD_ID, "cerebellum_board_xl_page2"),
            new net.minecraft.world.item.BlockItem(CEREBELLUM_BOARD_XL_PAGE2_BLOCK, new net.minecraft.world.item.Item.Properties()));
        Registry.register(BuiltInRegistries.BLOCK, ResourceLocation.fromNamespaceAndPath(MOD_ID, "cerebellum_board_7x7_page2"), CEREBELLUM_BOARD_7X7_PAGE2_BLOCK);
        Registry.register(BuiltInRegistries.ITEM, ResourceLocation.fromNamespaceAndPath(MOD_ID, "cerebellum_board_7x7_page2"),
            new net.minecraft.world.item.BlockItem(CEREBELLUM_BOARD_7X7_PAGE2_BLOCK, new net.minecraft.world.item.Item.Properties()));
        Registry.register(BuiltInRegistries.BLOCK,
            ResourceLocation.fromNamespaceAndPath(MOD_ID, "cerebellum_board_becerebellumed"), CEREBELLUM_BOARD_BECEREBELLUMED_BLOCK);
        Registry.register(BuiltInRegistries.ITEM,
            ResourceLocation.fromNamespaceAndPath(MOD_ID, "cerebellum_board_becerebellumed"),
            new net.minecraft.world.item.BlockItem(CEREBELLUM_BOARD_BECEREBELLUMED_BLOCK, new net.minecraft.world.item.Item.Properties()));
        Registry.register(BuiltInRegistries.BLOCK, ResourceLocation.fromNamespaceAndPath(MOD_ID, "website_board"), WEBSITE_BLOCK);
        Registry.register(BuiltInRegistries.ITEM, ResourceLocation.fromNamespaceAndPath(MOD_ID, "website_board"),
            new net.minecraft.world.item.BlockItem(WEBSITE_BLOCK, new net.minecraft.world.item.Item.Properties()));
        Registry.register(BuiltInRegistries.BLOCK, ResourceLocation.fromNamespaceAndPath(MOD_ID, "kcard_display_cabinet"), KCARD_DISPLAY_CABINET_BLOCK);
        Registry.register(BuiltInRegistries.ITEM, ResourceLocation.fromNamespaceAndPath(MOD_ID, "kcard_display_cabinet"),
            new net.minecraft.world.item.BlockItem(KCARD_DISPLAY_CABINET_BLOCK, new net.minecraft.world.item.Item.Properties()));
        // 模型 NPC（S3）：放置物品用 NpcModelBlockItem（useOn 里做 isAdmin 服务端权威校验）
        Registry.register(BuiltInRegistries.BLOCK, ResourceLocation.fromNamespaceAndPath(MOD_ID, "npc_model"), NPC_MODEL_BLOCK);
        Registry.register(BuiltInRegistries.ITEM, ResourceLocation.fromNamespaceAndPath(MOD_ID, "npc_model"),
            new com.kghua.npcai.block.NpcModelBlockItem(NPC_MODEL_BLOCK, new net.minecraft.world.item.Item.Properties()));
        // 接待 NPC（3.4.0）：同放置/拆除/右键功能，独立烘焙模型
        Registry.register(BuiltInRegistries.BLOCK, ResourceLocation.fromNamespaceAndPath(MOD_ID, "npc_reception_model"), NPC_RECEPTION_BLOCK);
        Registry.register(BuiltInRegistries.ITEM, ResourceLocation.fromNamespaceAndPath(MOD_ID, "npc_reception_model"),
            new com.kghua.npcai.block.NpcModelBlockItem(NPC_RECEPTION_BLOCK, new net.minecraft.world.item.Item.Properties()));

        // 本模组专属创造栏（10-05）：取代原 ItemGroupEvents.modifyEntriesEvent(OP_BLOCKS)——
        // 用户要求模组物品不再挤在管理员栏。栏位追加在原版各栏之后（原版 Builder 无排序 API，可接受）。
        Registry.register(BuiltInRegistries.CREATIVE_MODE_TAB, ITEM_GROUP, FabricItemGroup.builder()
            .title(Component.translatable("itemGroup.western_cowboy.main"))
            .icon(() -> new ItemStack(KCARD_DISPLAY_CABINET_BLOCK))
            .displayItems((context, entries) -> {
                entries.accept(NPC_ADMIN_TOOL);
                entries.accept(CEREBELLUM_BOARD_BLOCK);
                entries.accept(CEREBELLUM_BOARD_MEDIUM_BLOCK);
                entries.accept(CEREBELLUM_BOARD_LARGE_BLOCK);
                entries.accept(CEREBELLUM_BOARD_XL_BLOCK);
                entries.accept(CEREBELLUM_BOARD_7X7_BLOCK);
                // 小脑榜副页（11-11）：5 个尺寸的第二页
                entries.accept(CEREBELLUM_BOARD_PAGE2_BLOCK);
                entries.accept(CEREBELLUM_BOARD_MEDIUM_PAGE2_BLOCK);
                entries.accept(CEREBELLUM_BOARD_LARGE_PAGE2_BLOCK);
                entries.accept(CEREBELLUM_BOARD_XL_PAGE2_BLOCK);
                entries.accept(CEREBELLUM_BOARD_7X7_PAGE2_BLOCK);
                entries.accept(CEREBELLUM_BOARD_BECEREBELLUMED_BLOCK);
                entries.accept(WEBSITE_BLOCK);
                entries.accept(KCARD_DISPLAY_CABINET_BLOCK);
                entries.accept(NPC_MODEL_BLOCK);
                entries.accept(NPC_RECEPTION_BLOCK);
                // 监守者手臂（3.4.31，用户要求）：唯一有实际用途的监守者物品，放进本模组创造栏；
                // 其余监守者物品只是商店图标/购买凭证，仍不暴露。
                entries.accept(com.cowboymod.warden.WardenItems.WARDEN_ARM);
                // 幽匿声爆（3.4.45）：同样有实际用途的监守者物品
                entries.accept(com.cowboymod.warden.WardenItems.WARDEN_SONIC_BOMB);
            })
            .build());
        Registry.register(BuiltInRegistries.BLOCK_ENTITY_TYPE, ResourceLocation.fromNamespaceAndPath(MOD_ID, "cerebellum_board"), CEREBELLUM_BOARD_BE);
        Registry.register(BuiltInRegistries.BLOCK_ENTITY_TYPE, ResourceLocation.fromNamespaceAndPath(MOD_ID, "kcard_display_cabinet"), KCARD_DISPLAY_CABINET_BE);
        Registry.register(BuiltInRegistries.BLOCK_ENTITY_TYPE, ResourceLocation.fromNamespaceAndPath(MOD_ID, "npc_model"), NPC_MODEL_BE);

        // 模型 NPC 拆除门闸：仅 NPC 管理员可拆（Fabric 破坏 veto，非管理员 removeBlock 不发生）
        com.kghua.npcai.block.NpcModelBlock.registerBreakGuard();

        PlayerPendingTracker.registerEvents();

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            TallaiCommand.register(dispatcher);
            PlayNpcCommand.register(dispatcher);
        });

        registerServerNetworkHandlers();
        DeathEventHandler.register();
        // 测试角色（3.4.29）：NPC 管理端「测试设置」——窗口内按概率强制刷新角色，并与角色卡互通
        com.kghua.npcai.service.TestRoleService.register();
        // 战绩采集（3.2.5 / W4）：谋杀 + 职业轮选逐局记录，局终入磁盘队列上报（game.match）
        com.kghua.npcai.match.MatchRecorder.register();

        // 玩家进入服务器时，将服务端默认 AI API URL 同步给客户端
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            // 3.2.4（W3）：记入名字→实际 UUID 索引（网站 game_id 大小写不一致时的解析依据）
            PlayerNameIndex.remember(handler.getPlayer());
            String defaultUrl = NpcAiServerConfig.getDefaultAiApiUrl();
            sender.sendPacket(new SyncAiConfigPacket(defaultUrl,
                PlayerMapGroupStorage.isMember(handler.getPlayer().getUUID()),
                NpcAdminStorage.isAdmin(handler.getPlayer().getUUID()),
                handler.getPlayer().hasPermissions(2)));
            // 同步小脑设置与排行榜数据（小脑榜方块依赖）
            sender.sendPacket(new SyncCerebellumSettingsPacket(
                CerebellumStorage.getSettings(), buildCerebellumLeaderboard(server), buildBeCerebellumed(server)));

            // 同步问卷绑定邮箱状态（管理端按钮显示当前绑定问卷）
            MailBindingStorage.Binding mb = null;
            try {
                mb = MailBindingStorage.get();
            } catch (RuntimeException failure) {
                LOGGER.error("Mail binding unavailable; joining player receives no binding authorization", failure);
            }
            sender.sendPacket(new SyncMailBindingPacket(mb == null ? "" : mb.questionnaireId,
                mb == null ? "" : bindingTitle(mb.questionnaireId)));

            // 同步投稿奖励设置（管理端投稿奖励分区显示）
            sender.sendPacket(new SyncContributionRewardsPacket(ContributionRewardStorage.getSettings()));

            // 投递未过期且该玩家尚未收到的邮件（含投稿奖励邮箱）
            deliverPendingMailToPlayer(handler.getPlayer());
            com.kghua.npcai.service.QuestionnaireService.retryPendingRewards();

            // 补发被小脑补偿（挂起队列上线重试，仅投递成功后移除）
            ServerPlayer joiningComp = handler.getPlayer();
            for (CompensationPending cp : CompensationSettingsStore.getPending()) {
                if (cp.uuid.equals(joiningComp.getUUID())) {
                    // Pre-upgrade pending entries have no stable attempt receipt. Do not attach cards
                    // again when the old send may have succeeded before its local marker was saved.
                    retainLegacyCompensation(cp);
                }
            }
            // 被脑榜每日清空兜底：跨天惰性重置（首次发生重置时顺带清空被脑榜计分板）
            if (CerebellumStorage.ensureBeDailyReset()) {
                DeathEventHandler.clearBeScoreboard(server);
            }
            // 自动补偿兜底：阈值中途改小、玩家上线时检查一次（幂等，今日已发不重复发）
            checkAutoCompensation(server, joiningComp.getUUID());

            // 执行离线排队交易（网站发起的 buy 在买家离线时入队，上线后走在线路径完成）
            PendingTradeQueue.flushPlayer(joiningComp, server);

            // 补发离线期间获得的投稿奖励（每期前三名：身份卡/抽奖次数需在线发放，邮箱已随上线投递）
            ServerPlayer joining = handler.getPlayer();
            ContributionRewardStorage.PendingReward pending = ContributionRewardStorage.takePending(joining.getUUID());
            if (pending != null) {
                grantReward(joining, pending.cards, pending.lottery);
                joining.sendSystemMessage(Component.literal("§6投稿奖励已发送至邮箱，请查收！"));
            }

            // 上线即应用称号（有称号的立即入队；无称号不触碰任何队伍）
            TitleManager.ensurePlayerTitle(joining);
        });

        ServerLifecycleEvents.SERVER_STARTING.register(server -> {
            com.kghua.npcai.data.NpcAiPaths.bindServer(server);
            PlayerPendingTracker.load();
            PlayerMapGroupStorage.load();
            NpcAdminStorage.load();
            MailBindingStorage.load();
            ContributionRewardStorage.load();
            TitleStorage.load();
            // 清理称号系统自己名下的空队伍（离线改名残留/崩溃残留；绝不动其他队伍）
            TitleManager.cleanupOrphanTeams(server);
            // 预加载服务端配置并执行自动迁移（模板补缺写回；早于 SERVER_STARTED 的 WebBridge.start 与玩家 JOIN）
            ConfigFileManager.migrateIfNeeded();
            // 预加载 NPC 单例数据，避免区块加载时触发磁盘扫描
            NpcDataManager.loadAll();
            // 全局传送点（所有 NPC 共享；首次加载自动从历史 NPC 数据迁移）
            TeleportPointStorage.load();
        });

        // 服务器启动完成后预生成 NPC，避免玩家进入时区块加载触发卡顿
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            ensureCerebellumObjectives(server);
            // 启动时补结算：服务器离线期间到期未结算的投稿期
            autoSettleContributionPeriods(server);
            // S3：模型 NPC 是新方块体系（管理员用物品手工摆放），不再有实体重生段；
            // 旧 NPC 数据（NpcData）原样保留、由 mainNpcData 沿用，绝不删除。

            // 网站互通桥接：mod 作为 WS 客户端连出（配置在 npcai-server.json 的 web_bridge 节）
            WebBridge.start(server);
        });

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            // 每 tick：有称号的玩家确保队伍存在/前缀正确/颜色正确/已入队（游戏会吞队伍，每秒兜底不够）
            TitleManager.ensureAllTitles(server);
            if (server.getTickCount() % 20 == 0) {
                // 每10分钟整分时刻（分钟%10==0）提醒有未完成事项的玩家
                java.time.LocalDateTime now = java.time.LocalDateTime.now();
                if (now.getMinute() % 10 == 0 && now.getSecond() < 2 && lastReminderMinute != now.getMinute()) {
                    lastReminderMinute = now.getMinute();
                    sendPendingReminders(server);
                }
                // 投稿点赞提醒：单独 20 分钟一次（不并入上面 10 分钟的提醒）
                if (now.getMinute() % 20 == 0 && now.getSecond() < 2 && lastLikeReminderMinute != now.getMinute()) {
                    lastLikeReminderMinute = now.getMinute();
                    sendLikeReminders(server);
                }
            }
            if (server.getTickCount() % 6000 == 0) { // 每 5 分钟保存一次
                NpcDataManager.saveAll();
                PlayerMapGroupStorage.save();
                TitleStorage.save();
            }
            // 每2秒检测小脑计分板变化并广播（管理员 /scoreboard 指令修改实时同步到管理端与小脑榜方块）
            if (server.getTickCount() % 40 == 0) {
                broadcastCerebellumIfChanged(server);
            }
            if (server.getTickCount() % 200 == 0) {
                com.kghua.npcai.service.MailService.retryPublished(server);
                com.kghua.npcai.service.QuestionnaireService.retryPendingRewards();
            }
            // 每60秒检测：投稿期数到期自动结算（每期时间一到自动结算前三名奖励）
            if (server.getTickCount() % 1200 == 0) {
                autoSettleContributionPeriods(server);
            }
        });

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            WebBridge.stop();
            NpcDataManager.saveAll();
            PlayerPendingTracker.save();
            PlayerMapGroupStorage.save();
            TitleStorage.save();
            com.kghua.npcai.data.AtomicFiles.flushAsync();
        });

        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            com.kghua.npcai.data.NpcAiPaths.unbindServer();
        });

        LOGGER.info("NPC AI service initialized!");
    }

    private static String lastCerebellumDigest = "";

    private static void broadcastCerebellumIfChanged(MinecraftServer server) {
        try {
            var scoreboard = server.getScoreboard();
            var currentObj = scoreboard.getObjective("kgxnbang");
            var punishObj = scoreboard.getObjective("kgxnbang_punish");
            if (currentObj == null && punishObj == null) return;

            StringBuilder sb = new StringBuilder();
            for (var holder : scoreboard.getTrackedPlayers()) {
                String name = holder.getScoreboardName();
                if (name == null) continue;
                sb.append(name).append('=');
                try {
                    if (currentObj != null) sb.append(scoreboard.getOrCreatePlayerScore(holder, currentObj).get());
                } catch (Exception ignored) {
                }
                sb.append(',');
                try {
                    if (punishObj != null) sb.append(scoreboard.getOrCreatePlayerScore(holder, punishObj).get());
                } catch (Exception ignored) {
                }
                sb.append(';');
            }
            String digest = sb.toString();
            if (digest.equals(lastCerebellumDigest)) return;
            lastCerebellumDigest = digest;

            SyncCerebellumSettingsPacket sync = new SyncCerebellumSettingsPacket(
                CerebellumStorage.getSettings(), buildCerebellumLeaderboard(server), buildBeCerebellumed(server));
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                ServerPlayNetworking.send(p, sync);
            }
        } catch (Exception e) {
            LOGGER.error("Failed to broadcast cerebellum", e);
        }
    }

    private void registerPayloadTypes() {
        PayloadTypeRegistry.playC2S().register(RequestNpcDataPacket.TYPE, RequestNpcDataPacket.CODEC);
        // 模型 NPC 补命中（S3）：客户端命中动画伸出部分 → 服务端 NpcPanelService 统一分发
        PayloadTypeRegistry.playC2S().register(com.kghua.npcai.network.NpcInteractC2S.TYPE,
            com.kghua.npcai.network.NpcInteractC2S.CODEC);
        PayloadTypeRegistry.playC2S().register(TeleportRequestPacket.TYPE, TeleportRequestPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(AddTeleportPointPacket.TYPE, AddTeleportPointPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(RemoveTeleportPointPacket.TYPE, RemoveTeleportPointPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(SubmitFeedbackPacket.TYPE, SubmitFeedbackPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(CreateQuestionnairePacket.TYPE, CreateQuestionnairePacket.CODEC);
        PayloadTypeRegistry.playC2S().register(DeleteQuestionnairePacket.TYPE, DeleteQuestionnairePacket.CODEC);
        PayloadTypeRegistry.playC2S().register(ExportQuestionnairePacket.TYPE, ExportQuestionnairePacket.CODEC);
        PayloadTypeRegistry.playC2S().register(SubmitQuestionnaireResponsePacket.TYPE, SubmitQuestionnaireResponsePacket.CODEC);
        PayloadTypeRegistry.playC2S().register(SendMailPacket.TYPE, SendMailPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(BindMailQuestionnairePacket.TYPE, BindMailQuestionnairePacket.CODEC);
        PayloadTypeRegistry.playC2S().register(RequestPlayerListPacket.TYPE, RequestPlayerListPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(ManagePlayerPacket.TYPE, ManagePlayerPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(RequestFeedbackPacket.TYPE, RequestFeedbackPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(ExportFeedbackPacket.TYPE, ExportFeedbackPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(RequestMailsPacket.TYPE, RequestMailsPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(OpenMailboxPacket.TYPE, OpenMailboxPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(DeleteMailPacket.TYPE, DeleteMailPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(RequestQuestionnairesPacket.TYPE, RequestQuestionnairesPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(HideQuestionnairePacket.TYPE, HideQuestionnairePacket.CODEC);
        PayloadTypeRegistry.playC2S().register(SaveCompensationRulesPacket.TYPE, SaveCompensationRulesPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(SaveCompensationSettingsPacket.TYPE, SaveCompensationSettingsPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(SendCompensationPacket.TYPE, SendCompensationPacket.CODEC);
        // 测试角色（3.4.29）：NPC 管理端「测试设置」
        PayloadTypeRegistry.playC2S().register(com.kghua.npcai.network.SaveTestRolePacket.TYPE,
            com.kghua.npcai.network.SaveTestRolePacket.CODEC);
        PayloadTypeRegistry.playC2S().register(com.kghua.npcai.network.RemoveTestRolePacket.TYPE,
            com.kghua.npcai.network.RemoveTestRolePacket.CODEC);
        PayloadTypeRegistry.playC2S().register(SaveCerebellumSettingsPacket.TYPE, SaveCerebellumSettingsPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(SaveContributionRewardsPacket.TYPE, SaveContributionRewardsPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(SubmitContributionPacket.TYPE, SubmitContributionPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(RequestContributionsPacket.TYPE, RequestContributionsPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(LikeContributionPacket.TYPE, LikeContributionPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(ApproveContributionPacket.TYPE, ApproveContributionPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(ExportCerebellumPacket.TYPE, ExportCerebellumPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(ExecuteAiCommandPacket.TYPE, ExecuteAiCommandPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(RequestMapTeleportPacket.TYPE, RequestMapTeleportPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(RequestTitlePacket.TYPE, RequestTitlePacket.CODEC);
        PayloadTypeRegistry.playC2S().register(SaveTitlePacket.TYPE, SaveTitlePacket.CODEC);
        PayloadTypeRegistry.playS2C().register(OpenMapTeleportPacket.TYPE, OpenMapTeleportPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(SyncTitlePacket.TYPE, SyncTitlePacket.CODEC);

        PayloadTypeRegistry.playS2C().register(OpenNpcChatPacket.TYPE, OpenNpcChatPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(OpenNpcAdminPacket.TYPE, OpenNpcAdminPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(SyncNpcDataPacket.TYPE, SyncNpcDataPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(SyncFeedbackPacket.TYPE, SyncFeedbackPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(SyncQuestionnairesPacket.TYPE, SyncQuestionnairesPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(SyncPlayerListPacket.TYPE, SyncPlayerListPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(SyncMailsPacket.TYPE, SyncMailsPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(SyncMailBindingPacket.TYPE, SyncMailBindingPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(SyncCompensationRulesPacket.TYPE, SyncCompensationRulesPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(SyncCompensationSettingsPacket.TYPE, SyncCompensationSettingsPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(com.kghua.npcai.network.SyncTestRolesPacket.TYPE,
            com.kghua.npcai.network.SyncTestRolesPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(SyncCerebellumSettingsPacket.TYPE, SyncCerebellumSettingsPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(SyncContributionRewardsPacket.TYPE, SyncContributionRewardsPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(SyncAiConfigPacket.TYPE, SyncAiConfigPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(SyncContributionsPacket.TYPE, SyncContributionsPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(ExportResultPacket.TYPE, ExportResultPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(ExecuteAiCommandResultPacket.TYPE, ExecuteAiCommandResultPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(OpenWebsiteConfirmPacket.TYPE, OpenWebsiteConfirmPacket.CODEC);
        // 列车竞猜快捷面板（09-09 需求 5）：C2S 面板选项下注 / S2C 面板数据（predict.panel 下行转发）
        PayloadTypeRegistry.playC2S().register(GuessingBetPacket.TYPE, GuessingBetPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(OpenGuessingPanelPacket.TYPE, OpenGuessingPanelPacket.CODEC);
    }

    private void registerServerNetworkHandlers() {
        // 模型 NPC 补命中（S3）：客户端动画四肢/手机伸出选中盒之外的部分命中 → 统一分发
        ServerPlayNetworking.registerGlobalReceiver(NpcInteractC2S.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                com.kghua.npcai.service.NpcPanelService.dispatch(context.player(), payload.blockPos());
            });
        });

        // 玩家请求同步 NPC 数据（打开传送界面时）——S3：数据来自共用单例，不再查实体
        ServerPlayNetworking.registerGlobalReceiver(RequestNpcDataPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> sendNpcData(context.player()));
        });

        // 玩家请求传送到某传送点
        ServerPlayNetworking.registerGlobalReceiver(TeleportRequestPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                // 对局进行中禁止传送（NPC管理员豁免）——服务端权威校验，防止绕过客户端
                if (isGameInProgressServer(player)) {
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c游戏中无法使用传送"));
                    return;
                }
                // 门闸：地图组成员或 NPC 管理员（entityId 已废弃，恒忽略）
                if (!PlayerMapGroupStorage.isMember(player.getUUID()) && !NpcAdminStorage.isAdmin(player.getUUID())) {
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "§c你不是地图组成员，无法使用传送面板（请管理员在管理界面添加）"));
                    return;
                }
                // 全局传送点：所有模型 NPC 共享互通
                for (TeleportPoint p : TeleportPointStorage.getPoints()) {
                    if (p.name().equals(payload.pointName())) {
                        player.teleportTo(p.x(), p.y(), p.z());
                        player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                            "§a已传送到：" + p.name()
                        ));
                        return;
                    }
                }
                player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c传送点不存在"));
            });
        });

        // 管理员添加传送点（全局存储，所有模型 NPC 共享互通）——isAdmin 门闸
        ServerPlayNetworking.registerGlobalReceiver(AddTeleportPointPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                if (!NpcAdminStorage.isAdmin(player.getUUID())) {
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c您不是NPC管理员"));
                    return;
                }
                // 同名传送点直接替换，避免重复
                TeleportPointStorage.addPoint(new TeleportPoint(
                    payload.name(), payload.x(), payload.y(), payload.z(), System.currentTimeMillis(),
                    payload.category() != null ? payload.category() : "其他"
                ));
                player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                    "§a已添加传送点：" + payload.name()
                ));
                sendNpcData(player);
            });
        });

        // 管理员删除传送点（全局存储）——isAdmin 门闸
        ServerPlayNetworking.registerGlobalReceiver(RemoveTeleportPointPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                if (!NpcAdminStorage.isAdmin(player.getUUID())) {
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c您不是NPC管理员"));
                    return;
                }
                TeleportPointStorage.removePoint(payload.name());
                player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                    "§a已删除传送点：" + payload.name()
                ));
                sendNpcData(player);
            });
        });

        // S3：旧「保存 NPC 设置 / 删除 NPC」处理器随实体体系退役（设置页签已删；
        // 模型 NPC 由物品摆放、方块拆除——数据永不删除）。

        // 玩家提交反馈
        ServerPlayNetworking.registerGlobalReceiver(SubmitFeedbackPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                FeedbackStorage.save(player.getName().getString(), payload.anonymous(), payload.content());
                PlayerPendingTracker.clearFeedbackPending(player.getUUID());
                player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§a反馈已提交，感谢建议"));
            });
        });

        // 管理员创建问卷
        ServerPlayNetworking.registerGlobalReceiver(CreateQuestionnairePacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                if (!isNpcAdminOrOp(player)) {
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c无权限操作问卷"));
                    return;
                }
                try {
                    com.kghua.npcai.service.QuestionnaireService.validateDefinition(
                        payload.title(), payload.questions(), payload.startAt(), payload.endAt());
                    Questionnaire q = new Questionnaire(payload.id());
                    q.setTitle(payload.title().trim());
                    q.setQuestions(payload.questions());
                    q.setHints(payload.hints());
                    q.setStartAt(payload.startAt());
                    q.setEndAt(payload.endAt());
                    q.setCreatedAt(System.currentTimeMillis());
                    if (!QuestionnaireStorage.save(q)) {
                        player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c问卷保存失败"));
                        return;
                    }
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§a问卷已发布：" + q.getTitle()));
                    syncQuestionnaires(player);
                } catch (com.kghua.npcai.webbridge.WebException e) {
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c" + e.getMessage()));
                }
            });
        });

        // 管理员删除问卷
        ServerPlayNetworking.registerGlobalReceiver(DeleteQuestionnairePacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                if (!isNpcAdminOrOp(player)) {
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c无权限操作问卷"));
                    return;
                }
                QuestionnaireStorage.delete(payload.questionnaireId());
                player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§a问卷已删除"));
                syncQuestionnaires(player);
            });
        });

        // 管理员导出问卷（导出内容发回客户端，由客户端保存到本地游戏文件夹）
        ServerPlayNetworking.registerGlobalReceiver(ExportQuestionnairePacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                if (!isNpcAdminOrOp(player)) {
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c无权限导出问卷"));
                    return;
                }
                Questionnaire q = QuestionnaireStorage.get(payload.questionnaireId());
                if (q == null) {
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c问卷不存在"));
                    return;
                }
                String[] result = QuestionnaireStorage.exportToMarkdownText(q);
                if (result != null) {
                    ServerPlayNetworking.send(player, new ExportResultPacket("diaocha", result[0], result[1]));
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§a问卷已导出：" + result[0]));
                } else {
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c问卷导出失败"));
                }
            });
        });

        // 玩家提交问卷
        ServerPlayNetworking.registerGlobalReceiver(SubmitQuestionnaireResponsePacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                try {
                    var outcome = com.kghua.npcai.service.QuestionnaireService.submitValidated(
                        context.server(), player.getUUID(), player.getName().getString(),
                        payload.questionnaireId(), payload.answers());
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        outcome.mailSent() ? "§a问卷提交成功，邮件已自动发送到你的邮箱" : "§a问卷提交成功"));
                } catch (com.kghua.npcai.webbridge.WebException e) {
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c" + e.getMessage()));
                }
            });
        });

        // 管理员发送邮件
        ServerPlayNetworking.registerGlobalReceiver(SendMailPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer admin = context.player();
                if (!isNpcAdminOrOp(admin)) {
                    admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c无权限发送邮件"));
                    return;
                }
                sendMailToPlayers(admin, payload);
            });
        });

        // 管理端绑定/解除问卷→邮件（绑定瞬间快照当前邮件模板：标题/内容/指令/抽奖/有效期）
        ServerPlayNetworking.registerGlobalReceiver(BindMailQuestionnairePacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer admin = context.player();
                if (!isNpcAdminOrOp(admin)) {
                    admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c无权限操作"));
                    return;
                }
                try {
                    com.kghua.npcai.service.MailService.bindQuestionnaire(context.server(), admin.getName().getString(),
                        payload.questionnaireId(), payload.title(), payload.content(), payload.cards(),
                        payload.lotteryCount(), payload.endAt());
                    MailBindingStorage.Binding binding = MailBindingStorage.get();
                    admin.sendSystemMessage(Component.literal(binding.questionnaireId.isEmpty()
                        ? "§a已解除问卷绑定" : "§a已绑定问卷：奖励将在提交后自动投递，失败可独立补发"));
                    ServerPlayNetworking.send(admin, new SyncMailBindingPacket(
                        binding.questionnaireId, bindingTitle(binding.questionnaireId)));
                } catch (Exception e) {
                    NpcAiMod.LOGGER.error("Failed to bind mail questionnaire", e);
                    admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c问卷绑定失败"));
                }
            });
        });

        // 管理员请求在线玩家列表
        ServerPlayNetworking.registerGlobalReceiver(RequestPlayerListPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer admin = context.player();
                if (!isNpcAdminOrOp(admin)) return;
                syncPlayerList(admin);
            });
        });

        // 管理员管理玩家
        ServerPlayNetworking.registerGlobalReceiver(ManagePlayerPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer admin = context.player();
                if (!isNpcAdminOrOp(admin)) {
                    admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c无权限管理玩家"));
                    return;
                }
                ServerPlayer target = context.server().getPlayerList().getPlayer(payload.playerId());
                if (target == null) {
                    admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c目标玩家不在线"));
                    return;
                }
                switch (payload.action()) {
                    case "op" -> {
                        if (!admin.hasPermissions(3)) {
                            admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c仅 3 级及以上管理员可执行 OP 变更"));
                            return;
                        }
                        if (target.hasPermissions(2)) {
                            context.server().getPlayerList().deop(target.getGameProfile());
                            admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§a已取消 " + target.getName().getString() + " 的管理员权限"));
                        } else {
                            context.server().getPlayerList().op(target.getGameProfile());
                            admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§a已设置 " + target.getName().getString() + " 为管理员"));
                        }
                    }
                    case "mapgroup" -> {
                        if (PlayerMapGroupStorage.isMember(target.getUUID())) {
                            PlayerMapGroupStorage.remove(target.getUUID());
                            admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§a已将 " + target.getName().getString() + " 移出地图组"));
                        } else {
                            PlayerMapGroupStorage.add(target.getUUID());
                            admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§a已将 " + target.getName().getString() + " 添加为地图组成员"));
                        }
                    }
                    case "npcadmin" -> {
                        if (NpcAdminStorage.isAdmin(target.getUUID())) {
                            NpcAdminStorage.removeAdmin(target.getUUID());
                            admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§a已取消 " + target.getName().getString() + " 的NPC管理权限"));
                        } else {
                            NpcAdminStorage.addAdmin(target.getUUID());
                            admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§a已给予 " + target.getName().getString() + " NPC管理权限"));
                        }
                    }
                    case "role" -> {
                        String roleName = payload.value().trim();
                        String roleId = RoleRepository.getEnglishId(roleName);
                        io.wifi.starrailexpress.api.SRERole matchedRole = null;
                        for (var r : io.wifi.starrailexpress.api.TMMRoles.ROLES.values()) {
                            if (r.identifier().toString().equals(roleId)
                                    || (!roleId.contains(":") && r.identifier().getPath().equals(roleId))) {
                                matchedRole = r;
                                break;
                            }
                        }
                        if (matchedRole == null) {
                            admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c未找到身份：" + roleName + "(" + roleId + ")"));
                            return;
                        }
                        var taskComp = io.wifi.starrailexpress.cca.SREPlayerTaskComponent.KEY.get(target);
                        taskComp.clear();
                        taskComp.sync();
                        org.agmas.noellesroles.utils.RoleUtils.changeRole(target, matchedRole, true, false, false);
                        admin.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                            "§a已给予身份 " + roleName + "(" + matchedRole.identifier() + ")"));
                    }
                    default -> admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c未知操作"));
                }
                syncPlayerList(admin);
            });
        });

        // 管理员请求反馈列表
        ServerPlayNetworking.registerGlobalReceiver(RequestFeedbackPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer admin = context.player();
                if (!isNpcAdminOrOp(admin)) return;
                List<FeedbackEntry> filtered = new ArrayList<>();
                for (FeedbackEntry e : FeedbackStorage.loadAll()) {
                    if (e.timestamp() >= payload.startAt() && e.timestamp() <= payload.endAt()) {
                        filtered.add(e);
                    }
                }
                ServerPlayNetworking.send(admin, new SyncFeedbackPacket(filtered));
            });
        });

        // 管理员导出选中反馈（导出内容发回客户端，由客户端保存到本地游戏文件夹）
        ServerPlayNetworking.registerGlobalReceiver(ExportFeedbackPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer admin = context.player();
                if (!isNpcAdminOrOp(admin)) {
                    admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c无权限导出反馈"));
                    return;
                }
                try {
                    String date = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"));
                    String fileName = "导出_" + date + ".md";
                    StringBuilder sb = new StringBuilder();
                    for (FeedbackEntry e : FeedbackStorage.loadAll()) {
                        if (!payload.fileNames().contains(e.fileName())) continue;
                        String name = e.anonymous() ? "匿名玩家" : e.playerName();
                        sb.append(name).append("\n");
                        sb.append(formatFeedbackTime(e.timestamp())).append("\n");
                        sb.append(e.content()).append("\n\n");
                    }
                    ServerPlayNetworking.send(admin, new ExportResultPacket("fankui", fileName, sb.toString()));
                    admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§a反馈已导出：" + fileName));
                } catch (Exception e) {
                    NpcAiMod.LOGGER.error("Failed to export feedback", e);
                    admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c反馈导出失败"));
                }
            });
        });

        // 管理员请求邮件记录列表
        ServerPlayNetworking.registerGlobalReceiver(RequestMailsPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer admin = context.player();
                if (!isNpcAdminOrOp(admin)) return;
                ServerPlayNetworking.send(admin, new SyncMailsPacket(MailStorage.loadAll()));
            });
        });

        // 玩家请求打开列车邮箱界面（接入 habitrain_lottery 邮箱系统）
        ServerPlayNetworking.registerGlobalReceiver(OpenMailboxPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                MailBridge.openMailbox(context.player());
            });
        });

        // 管理员删除邮件记录
        ServerPlayNetworking.registerGlobalReceiver(DeleteMailPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer admin = context.player();
                if (!isNpcAdminOrOp(admin)) {
                    admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c无权限删除邮件记录"));
                    return;
                }
                MailStorage.delete(payload.mailId());
                ServerPlayNetworking.send(admin, new SyncMailsPacket(MailStorage.loadAll()));
                admin.sendSystemMessage(net.minecraft.network.chat.Component.literal("§a邮件记录已删除"));
            });
        });

        // 玩家请求问卷列表
        ServerPlayNetworking.registerGlobalReceiver(RequestQuestionnairesPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                List<Questionnaire> all = QuestionnaireStorage.loadAll();
                all = QuestionnaireStorage.filterVisibleForPlayer(all, player.getUUID());
                ServerPlayNetworking.send(player, new SyncQuestionnairesPacket(all));
            });
        });

        // 玩家隐藏已填写问卷
        ServerPlayNetworking.registerGlobalReceiver(HideQuestionnairePacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                QuestionnaireStorage.hideForPlayer(player.getUUID(), payload.questionnaireId());
                List<Questionnaire> visible = QuestionnaireStorage.filterVisibleForPlayer(QuestionnaireStorage.loadAll(), player.getUUID());
                ServerPlayNetworking.send(player, new SyncQuestionnairesPacket(visible));
                player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§a已隐藏该问卷"));
            });
        });

        // 管理员保存补偿规则
        ServerPlayNetworking.registerGlobalReceiver(SaveCompensationRulesPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer admin = context.player();
                if (!isNpcAdminOrOp(admin)) {
                    admin.sendSystemMessage(Component.literal("§c无权限修改补偿规则"));
                    return;
                }
                CompensationStorage.setAll(payload.rules());
                SyncCompensationRulesPacket sync = new SyncCompensationRulesPacket(CompensationStorage.getAll());
                for (ServerPlayer p : context.server().getPlayerList().getPlayers()) {
                    ServerPlayNetworking.send(p, sync);
                }
            });
        });

        // 管理员保存被小脑补偿内容设置（四种身份卡张数+抽奖次数，管理端左侧自动保存）
        ServerPlayNetworking.registerGlobalReceiver(SaveCompensationSettingsPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer admin = context.player();
                if (!isNpcAdminOrOp(admin)) {
                    admin.sendSystemMessage(Component.literal("§c无权限修改补偿设置"));
                    return;
                }
                CompensationSettingsStore.setSettings(payload.settings());
                SyncCompensationSettingsPacket sync = new SyncCompensationSettingsPacket(CompensationSettingsStore.getSettings());
                for (ServerPlayer p : context.server().getPlayerList().getPlayers()) {
                    ServerPlayNetworking.send(p, sync);
                }
            });
        });

        // 测试角色（3.4.29）：管理员添加一条测试角色
        ServerPlayNetworking.registerGlobalReceiver(com.kghua.npcai.network.SaveTestRolePacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                if (!isNpcAdminOrOp(player)) {
                    player.sendSystemMessage(Component.literal("§c您不是NPC管理员"));
                    return;
                }
                String error = com.kghua.npcai.service.TestRoleService.saveFromAdmin(player, payload);
                if (error != null) {
                    player.sendSystemMessage(Component.literal("§c" + error));
                    return;
                }
                player.sendSystemMessage(Component.literal("§a测试角色已添加"));
                com.kghua.npcai.service.TestRoleService.sync(context.server());
            });
        });

        // 测试角色（3.4.29）：管理员删除一条测试角色
        ServerPlayNetworking.registerGlobalReceiver(com.kghua.npcai.network.RemoveTestRolePacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                if (!isNpcAdminOrOp(player)) {
                    player.sendSystemMessage(Component.literal("§c您不是NPC管理员"));
                    return;
                }
                String error = com.kghua.npcai.service.TestRoleService.removeFromAdmin(player, payload.id());
                if (error != null) {
                    player.sendSystemMessage(Component.literal("§c" + error));
                    return;
                }
                player.sendSystemMessage(Component.literal("§a测试角色已删除"));
                com.kghua.npcai.service.TestRoleService.sync(context.server());
            });
        });

        // 管理员对被小脑玩家补发补偿（在线立即发放，离线排队上线补发）
        ServerPlayNetworking.registerGlobalReceiver(SendCompensationPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer admin = context.player();
                if (!isNpcAdminOrOp(admin)) {
                    admin.sendSystemMessage(Component.literal("§c无权限发送补偿"));
                    return;
                }
                if (payload.beCount() < 1) {
                    admin.sendSystemMessage(Component.literal("§c被脑次数无效"));
                    return;
                }
                CompensationSendResult r = sendCompensation(context.server(), payload.playerUuid(), payload.beCount(),
                    "ingame-compensation:" + UUID.randomUUID());
                if (r.ok()) {
                    admin.sendSystemMessage(Component.literal("§a已向 " + r.name() + " " + r.message()));
                } else {
                    admin.sendSystemMessage(Component.literal("§c" + r.message()));
                }
            });
        });

        // 玩家提交投稿
        ServerPlayNetworking.registerGlobalReceiver(SubmitContributionPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                String title = payload.title().trim();
                if (title.isEmpty()) {
                    player.sendSystemMessage(Component.literal("§c投稿标题不能为空"));
                    return;
                }
                if (!Contribution.TYPE_ROLE.equals(payload.contributionType())
                    && !Contribution.TYPE_MODIFIER.equals(payload.contributionType())) {
                    player.sendSystemMessage(Component.literal("§c投稿类型无效"));
                    return;
                }
                // 角色投稿必须选择阵营（修饰符投稿无阵营概念）
                String faction = payload.faction().trim();
                if (Contribution.TYPE_ROLE.equals(payload.contributionType())
                    && !java.util.Arrays.asList(Contribution.FACTIONS).contains(faction)) {
                    player.sendSystemMessage(Component.literal("§c请选择阵营"));
                    return;
                }
                // 每期投稿上限：角色+修饰符两个分区合计最多5个
                if (ContributionStorage.countSubmissions(player.getUUID(), Contribution.getCurrentPeriod())
                    >= ContributionStorage.MAX_SUBMISSIONS_PER_PERIOD) {
                    player.sendSystemMessage(Component.literal("§c本期两个分区合计最多投稿" + ContributionStorage.MAX_SUBMISSIONS_PER_PERIOD + "个内容"));
                    return;
                }
                Contribution c = new Contribution(UUID.randomUUID());
                c.setType(payload.contributionType());
                c.setTitle(title);
                c.setShortDesc(payload.shortDesc().trim());
                c.setDescription(payload.description().trim());
                c.setShop(payload.shop().trim());
                c.setBackground(payload.background().trim());
                c.setFaction(faction);
                c.setAuthorName(player.getName().getString());
                c.setAuthorId(player.getUUID());
                c.setCreatedAt(System.currentTimeMillis());
                c.setPeriod(Contribution.getCurrentPeriod());
                c.setApproved(true); // 10-08 免审改版：提交即发布，无需审核
                ContributionStorage.save(c);
                // 10-08 免审改版：奖励=每期各分区（角色/修饰符）点赞前三名固定 50/30/20 K币，期未结算时发邮件
                player.sendSystemMessage(Component.literal("§a投稿成功，已直接发布！每期各分区点赞前三名可获 50/30/20 K币奖励"));
                LOGGER.info("New contribution '{}' by {}", c.getTitle(), c.getAuthorName());
            });
        });

        // AI对话指令执行（玩家输入yes确认后触发；服务端按身份二次校验权限，防绕过）
        ServerPlayNetworking.registerGlobalReceiver(ExecuteAiCommandPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                String command = payload.command();
                if (player == null || command == null || command.trim().isEmpty()) {
                    return;
                }
                String cleaned = command.trim();
                while (cleaned.startsWith("/")) {
                    cleaned = cleaned.substring(1).trim();
                }
                if (cleaned.isEmpty() || !isAiCommandAllowed(player, cleaned)) {
                    ServerPlayNetworking.send(player, new ExecuteAiCommandResultPacket("§c该指令不可通过 NPC 对话执行"));
                    return;
                }
                context.server().getCommands().performPrefixedCommand(player.createCommandSourceStack(), cleaned);
            });
        });

        // 请求投稿列表
        ServerPlayNetworking.registerGlobalReceiver(RequestContributionsPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                sendContributionsTo(player);
            });
        });

        // 点赞/取消点赞
        ServerPlayNetworking.registerGlobalReceiver(LikeContributionPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                // 不能给自己的投稿点赞
                Contribution likeTarget = ContributionStorage.get(payload.contributionId());
                if (likeTarget != null
                    && likeTarget.getAuthorId() != null
                    && likeTarget.getAuthorId().equals(player.getUUID())) {
                    player.sendSystemMessage(Component.literal("§c不能给自己的投稿点赞"));
                    return;
                }
                Boolean result = ContributionStorage.toggleLike(player.getUUID(), payload.contributionId());
                if (result == null) {
                    player.sendSystemMessage(Component.literal("§c投稿不存在或今日点赞次数已用完"));
                    return;
                }
                if (result) {
                    player.sendSystemMessage(Component.literal("§a点赞成功！今日剩余 " + ContributionStorage.getRemainingLikes(player.getUUID()) + " 次"));
                } else {
                    player.sendSystemMessage(Component.literal("§7已取消点赞"));
                }
                sendContributionsTo(player);
            });
        });

        // 管理端审核投稿（10-08 免审改版后为兼容路径：通过=仅改归属期不再发奖励；不通过=删除作品+发驳回邮件）
        ServerPlayNetworking.registerGlobalReceiver(ApproveContributionPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                try {
                    // 仅管理端可审核
                    if (!isNpcAdminOrOp(player)) {
                        return;
                    }
                    Contribution c = ContributionStorage.get(payload.contributionId());
                    if (c == null) {
                        return;
                    }
                    // 防重复处理：已发布的作品忽略重复点击
                    if (c.isApproved()) {
                        return;
                    }
                    if (payload.approved()) {
                        // 审核通过：作品归属期数 = 审核通过时间所在期
                        // 10-08 免审改版：此路径不再发放奖励（奖励=每期各分区点赞前三名固定 K币，期未结算发邮件）
                        c.setApproved(true);
                        c.setPeriod(Contribution.getCurrentPeriod());
                        ContributionStorage.save(c);
                        player.sendSystemMessage(Component.literal("§a已审核通过：" + c.getTitle()));
                        LOGGER.info("Contribution approved by {}: {}", player.getName().getString(), c.getTitle());
                    } else {
                        // 审核不通过：直接删除作品 + 发送驳回邮件（无奖励）
                        if (!sendRewardMail(context.server(), c.getAuthorId(), c.getAuthorName(), "投稿驳回！",
                                "您的投稿由于特殊原因没有通过审核，无法领取投稿奖励。", 0,
                                "contribution-rejected:" + c.getId())) {
                            player.sendSystemMessage(Component.literal("§c驳回邮件发布保存失败，作品保留以便重试"));
                            return;
                        }
                        String title = c.getTitle();
                        ContributionStorage.delete(c.getId());
                        player.sendSystemMessage(Component.literal("§a已驳回并删除投稿：" + title));
                        LOGGER.info("Contribution rejected by {}: {}", player.getName().getString(), title);
                    }
                } catch (Exception e) {
                    LOGGER.error("Failed to process contribution approval {}", payload.contributionId(), e);
                } finally {
                    // 无论成功失败都刷新管理端列表，保证结果立即可见
                    if (player != null) {
                        sendContributionsTo(player);
                    }
                }
            });
        });

        // 管理端保存投稿奖励设置（NPC管理员或OP均可修改）
        ServerPlayNetworking.registerGlobalReceiver(SaveContributionRewardsPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer editor = context.player();
                if (!(NpcAdminStorage.isAdmin(editor.getUUID()) || editor.hasPermissions(2))) {
                    editor.sendSystemMessage(Component.literal("§c无权限修改投稿奖励设置"));
                    return;
                }
                ContributionRewardStorage.setSettings(payload.settings());
                LOGGER.info("投稿奖励设置已保存：由 {} 修改", context.player().getName().getString());
                SyncContributionRewardsPacket sync = new SyncContributionRewardsPacket(ContributionRewardStorage.getSettings());
                for (ServerPlayer p : context.server().getPlayerList().getPlayers()) {
                    ServerPlayNetworking.send(p, sync);
                }
            });
        });

        // 投稿奖励结算已改为自动：每期到期后由服务器自动结算（见 autoSettleContributionPeriods）

        // S3：旧「同步装备到 NPC」随实体体系退役（模型 NPC 渲染烘焙模型，不穿装备；
        // NpcData 的装备字段保留不动，数据不删）。

        // 地图组成员按X键请求打开传送面板：服务端确认身份
        // S3：不再要求存在 NPC（传送点本就是全局存储、所有模型 NPC 共享）——仍限地图组权限。
        ServerPlayNetworking.registerGlobalReceiver(RequestMapTeleportPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                // 对局进行中禁止打开传送面板（NPC管理员豁免）——服务端权威校验
                if (isGameInProgressServer(player)) {
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c游戏中无法使用传送"));
                    return;
                }
                // 地图组成员检查（NPC管理员豁免：服主/管理员不受成员限制，与对局拦截逻辑一致）
                boolean isMember = PlayerMapGroupStorage.isMember(player.getUUID())
                    || NpcAdminStorage.isAdmin(player.getUUID());
                if (!isMember) {
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "§c你不是地图组成员，无法使用传送面板（请管理员在管理界面添加）"));
                    return;
                }
                // npcEntityId/npcName 已废弃：恒 0/空串（客户端不再据此接 NPC 实体面板）
                ServerPlayNetworking.send(player, new OpenMapTeleportPacket(true, 0, ""));
            });
        });

        // 管理员打开某玩家的称号页：回发该玩家当前称号状态（预填编辑框 + 展示区）
        ServerPlayNetworking.registerGlobalReceiver(RequestTitlePacket.TYPE, (payload, context) -> {
            context.server().execute(() -> TitleManager.handleRequest(context.player(), payload));
        });

        // 管理员点击称号页确认：校验 → 落盘 → 在线立即生效 → 提示
        ServerPlayNetworking.registerGlobalReceiver(SaveTitlePacket.TYPE, (payload, context) -> {
            context.server().execute(() -> TitleManager.handleSave(context.player(), payload));
        });

        // 导出小脑榜为md文档
        ServerPlayNetworking.registerGlobalReceiver(ExportCerebellumPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                if (!isNpcAdminOrOp(player)) {
                    player.sendSystemMessage(Component.literal("§c无权限导出小脑榜"));
                    return;
                }
                try {
                    Map<UUID, Integer> deathCounts = CerebellumStorage.getAllCounts();
                    Map<UUID, Integer> punishmentCounts = CerebellumStorage.getAllPunishmentCounts();
                    Map<UUID, Integer> pendingCounts = CerebellumStorage.getAllPendingCounts();
                    Set<UUID> allUuids = new HashSet<>();
                    allUuids.addAll(deathCounts.keySet());
                    allUuids.addAll(punishmentCounts.keySet());
                    allUuids.addAll(pendingCounts.keySet());

                    // 玩家名
                    Map<UUID, String> nameMap = new HashMap<>();
                    for (ServerPlayer p : context.server().getPlayerList().getPlayers()) {
                        nameMap.put(p.getUUID(), p.getName().getString());
                    }
                    try {
                        for (var holder : context.server().getScoreboard().getTrackedPlayers()) {
                            String hn = holder.getScoreboardName();
                            if (hn == null || hn.isEmpty()) continue;
                            var profileOpt = context.server().getProfileCache().get(hn);
                            if (profileOpt.isPresent()) {
                                nameMap.putIfAbsent(profileOpt.get().getId(), hn);
                            }
                        }
                    } catch (Exception ignored) {
                    }

                    // 排序：惩罚降序 → 当前降序
                    List<UUID> sorted = new ArrayList<>(allUuids);
                    sorted.sort((a, b) -> {
                        int cmp = Integer.compare(punishmentCounts.getOrDefault(b, 0), punishmentCounts.getOrDefault(a, 0));
                        if (cmp != 0) return cmp;
                        return Integer.compare(deathCounts.getOrDefault(b, 0), deathCounts.getOrDefault(a, 0));
                    });

                    int requiredDeaths = CerebellumStorage.getSettings().getRequiredDeaths();
                    StringBuilder sb = new StringBuilder();
                    sb.append("# 小脑榜\n\n");
                    sb.append("| 序号 | 玩家 | 小脑次数(").append(requiredDeaths).append("次) | 惩罚次数 | 待执行 |\n");
                    sb.append("|---|---|---|---|---|\n");
                    int idx = 1;
                    for (UUID uuid : sorted) {
                        String name = nameMap.getOrDefault(uuid, uuid.toString().substring(0, 8));
                        sb.append("| ").append(idx++).append(" | ").append(name)
                            .append(" | ").append(deathCounts.getOrDefault(uuid, 0))
                            .append(" | ").append(punishmentCounts.getOrDefault(uuid, 0))
                            .append(" | ").append(pendingCounts.getOrDefault(uuid, 0)).append(" |\n");
                    }

                    String fileName = java.time.LocalDateTime.now()
                        .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")) + ".md";
                    // 导出内容发回客户端，由客户端保存到本地游戏文件夹
                    ServerPlayNetworking.send(player, new ExportResultPacket("xiaonao", fileName, sb.toString()));
                    player.sendSystemMessage(Component.literal("§a小脑榜已导出：" + fileName));
                } catch (Exception e) {
                    LOGGER.error("Failed to export cerebellum", e);
                    player.sendSystemMessage(Component.literal("§c小脑榜导出失败"));
                }
            });
        });

        // 管理员保存小脑设置
        ServerPlayNetworking.registerGlobalReceiver(SaveCerebellumSettingsPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer admin = context.player();
                if (!isNpcAdminOrOp(admin)) {
                    admin.sendSystemMessage(Component.literal("§c无权限修改小脑设置"));
                    return;
                }
                CerebellumStorage.setSettings(payload.settings());
                LOGGER.info("小脑设置已保存：由 {} 修改 [诅咒={}, 高大={}, 晕血症={}, 纳税={}, 偏执={}, 沙哑={}, 次数阈值={}, 身份卡扣次数={}({}次)]",
                    context.player().getName().getString(),
                    payload.settings().isCursedEnabled(), payload.settings().isTallEnabled(),
                    payload.settings().isHemophobiaEnabled(), payload.settings().isTaxedEnabled(),
                    payload.settings().isParanoidEnabled(), payload.settings().isHoarseEnabled(),
                    payload.settings().getRequiredDeaths(),
                    payload.settings().isCardUsePenaltyEnabled(),
                    payload.settings().getCardUsePenaltyAmount());
                SyncCerebellumSettingsPacket sync = new SyncCerebellumSettingsPacket(
                    CerebellumStorage.getSettings(), buildCerebellumLeaderboard(context.server()), buildBeCerebellumed(context.server()));
                for (ServerPlayer p : context.server().getPlayerList().getPlayers()) {
                    ServerPlayNetworking.send(p, sync);
                }
            });
        });

        // 快捷竞猜面板选项点击（09-09 需求 5）：C2S → 权威校验（客户端可伪造，pick 三选一 + 金额 10~50）→
        // 上行网站 predict.bet（addPredictBet 扣款下注）→ 结果经 predict.betAck 下行聊天反馈（PredictHandler）
        ServerPlayNetworking.registerGlobalReceiver(GuessingBetPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                String pick = payload.pick();
                int amount = payload.amount();
                boolean valid = ("good".equals(pick) || "neutral".equals(pick) || "killer".equals(pick))
                    && amount >= 10 && amount <= 50;
                if (!valid) {
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "§c快捷竞猜参数异常，已忽略（pick=" + pick + " amount=" + amount + "）"));
                    return;
                }
                com.google.gson.JsonObject ev = new com.google.gson.JsonObject();
                ev.addProperty("type", "event");
                com.google.gson.JsonObject body = new com.google.gson.JsonObject();
                body.addProperty("type", "predict.bet");
                com.google.gson.JsonObject data = new com.google.gson.JsonObject();
                data.addProperty("gameId", player.getName().getString());
                data.addProperty("pick", pick);
                data.addProperty("amount", amount);
                body.add("data", data);
                ev.add("event", body);
                if (!WebBridge.sendReliable(ev)) {
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c列车网站未连接，下注失败"));
                }
            });
        });
    }

    private static String formatFeedbackTime(long millis) {
        return LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(millis), java.time.ZoneId.of("Asia/Shanghai"))
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
    }

    private static int lastReminderMinute = -1;
    private static int lastLikeReminderMinute = -1;

    /** 投稿点赞提醒（每 20 分钟）：今日点赞没点完且当期还有作品可点（红点规则同源） */
    private static void sendLikeReminders(MinecraftServer server) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!PlayerPendingTracker.hasLikePending(player)) continue;
            int remaining = ContributionStorage.getRemainingLikes(player.getUUID());
            player.sendSystemMessage(Component.literal(
                "§e[提醒] 您今日还有 " + remaining + " 次投稿点赞未点！"));
        }
    }

    private static void sendPendingReminders(MinecraftServer server) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            int mailCount = 0;
            try {
                mailCount = MailBridge.getUnreadCount(player);
            } catch (Exception ignored) {
            }
            int questionnaireCount = 0;
            try {
                String playerName = player.getName().getString();
                UUID playerUuid = player.getUUID();
                for (com.kghua.npcai.data.Questionnaire q : com.kghua.npcai.data.QuestionnaireStorage.loadAll()) {
                    if (q.isActive() && !q.hasResponded(playerUuid, playerName)) {
                        questionnaireCount++;
                    }
                }
            } catch (Exception ignored) {
            }
            if (mailCount > 0) {
                player.sendSystemMessage(Component.literal("§e[提醒] 您有" + mailCount + "封未读邮件！"));
            }
            if (questionnaireCount > 0) {
                player.sendSystemMessage(Component.literal("§e[提醒] 您有" + questionnaireCount + "个未填问卷！"));
            }
        }
    }

    public static boolean isNpcAdminOrOp(ServerPlayer player) {
        return player != null && (NpcAdminStorage.isAdmin(player.getUUID()) || player.hasPermissions(2));
    }

    private static final Set<String> AI_MESSAGE_COMMANDS = Set.of("tell", "me", "teammsg");

    public static boolean isAiCommandAllowed(ServerPlayer player, String command) {
        if (player == null || command == null) return false;
        String normalized = command.trim();
        if (normalized.isEmpty() || normalized.length() > 512) return false;
        if (normalized.indexOf('\r') >= 0 || normalized.indexOf('\n') >= 0
                || normalized.indexOf('\0') >= 0 || normalized.indexOf(';') >= 0) {
            return false;
        }
        // Brigadier applies the permissions on the player's command source to every command.
        if (player.hasPermissions(2)) return true;
        String[] words = normalized.split("\\s+", 4);
        if (AI_MESSAGE_COMMANDS.contains(words[0])) return true;
        return words.length == 3 && words[0].equals("playnpc") && words[1].equals("ditu")
            && (words[2].equals("creative") || words[2].equals("adventure"))
            && (PlayerMapGroupStorage.isMember(player.getUUID()) || NpcAdminStorage.isAdmin(player.getUUID()))
            && !isGameInProgressServer(player);
    }

    /** 服务端判断当前是否对局进行中（NPC管理员豁免传送限制） */
    private static boolean isGameInProgressServer(ServerPlayer player) {
        return com.kghua.npcai.service.TrainStateService.isTeleportRestricted(player);
    }

    private static void syncQuestionnaires(ServerPlayer player) {
        ServerPlayNetworking.send(player, new SyncQuestionnairesPacket(QuestionnaireStorage.loadAll()));
    }

    private static void syncPlayerList(ServerPlayer admin) {
        List<SyncPlayerListPacket.PlayerInfo> list = new ArrayList<>();
        Scoreboard scoreboard = admin.getServer().getScoreboard();
        for (ServerPlayer p : admin.getServer().getPlayerList().getPlayers()) {
            PlayerTeam team = scoreboard.getPlayersTeam(p.getScoreboardName());
            String teamName = "";
            String teamColor = "";
            String playerColor = "";
            if (team != null) {
                teamName = team.getDisplayName().getString();
                TextColor tc = team.getDisplayName().getStyle().getColor();
                if (tc != null) {
                    teamColor = String.format("#%06X", tc.getValue() & 0xFFFFFF);
                }
                if (team.getColor() != ChatFormatting.RESET && team.getColor().getColor() != null) {
                    playerColor = formatTeamColor(team.getColor());
                }
            }
            boolean mapGroup = PlayerMapGroupStorage.isMember(p.getUUID());
            boolean npcAdmin = NpcAdminStorage.isAdmin(p.getUUID());
            list.add(new SyncPlayerListPacket.PlayerInfo(p.getUUID(), p.getName().getString(), p.hasPermissions(2), teamName, teamColor, playerColor, mapGroup, npcAdmin));
        }
        ServerPlayNetworking.send(admin, new SyncPlayerListPacket(list));
    }

    private static String formatTeamColor(ChatFormatting color) {
        Integer rgb = color.getColor();
        if (rgb == null || rgb == -1) return "";
        return String.format("#%06X", rgb & 0xFFFFFF);
    }

    private static ChatFormatting parseChatColor(String hex) {
        if (hex == null || hex.isEmpty()) return null;
        String c = hex.startsWith("#") ? hex.substring(1) : hex;
        try {
            int rgb = Integer.parseInt(c, 16);
            for (ChatFormatting fmt : ChatFormatting.values()) {
                if (fmt.isColor() && fmt.getColor() != null && fmt.getColor() == rgb) {
                    return fmt;
                }
            }
        } catch (NumberFormatException ignored) {
        }
        return null;
    }

    private static TextColor parseTextColor(String hex) {
        if (hex == null || hex.isEmpty()) return null;
        String c = hex.startsWith("#") ? hex.substring(1) : hex;
        try {
            return TextColor.fromRgb(Integer.parseInt(c, 16));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static ChatFormatting nearestChatColor(String hex) {
        TextColor tc = parseTextColor(hex);
        if (tc == null) return null;
        int r = (tc.getValue() >> 16) & 0xFF;
        int g = (tc.getValue() >> 8) & 0xFF;
        int b = tc.getValue() & 0xFF;
        ChatFormatting best = null;
        double bestDist = Double.MAX_VALUE;
        for (ChatFormatting fmt : ChatFormatting.values()) {
            if (!fmt.isColor() || fmt.getColor() == null) continue;
            int rgb = fmt.getColor();
            int fr = (rgb >> 16) & 0xFF;
            int fg = (rgb >> 8) & 0xFF;
            int fb = rgb & 0xFF;
            double dist = Math.pow(r - fr, 2) + Math.pow(g - fg, 2) + Math.pow(b - fb, 2);
            if (dist < bestDist) {
                bestDist = dist;
                best = fmt;
            }
        }
        return best;
    }

    /** 问卷绑定对应的问卷标题（用于同步给客户端显示按钮文本） */
    private static String bindingTitle(String questionnaireId) {
        if (questionnaireId == null || questionnaireId.isEmpty()) return "";
        try {
            Questionnaire q = QuestionnaireStorage.get(UUID.fromString(questionnaireId));
            return q != null ? q.getTitle() : "（问卷已删除）";
        } catch (Exception e) {
            return "";
        }
    }

    private static void sendMailToPlayers(ServerPlayer admin, SendMailPacket payload) {
        try {
            var result = com.kghua.npcai.service.MailService.publish(admin.getServer(), admin.getName().getString(),
                payload.title(), payload.content(), payload.cards(), payload.lotteryCount(), 0,
                payload.startAt(), payload.expiresAt(), payload.sendMode(), payload.playerNames(),
                "ingame:" + UUID.randomUUID());
            admin.sendSystemMessage(Component.literal("§a发布已保存，已完成投递 "
                + result.get("sent").getAsInt() + " 位玩家；待投递任务会自动重试"));
        } catch (Exception failure) {
            LOGGER.error("Failed to publish mail", failure);
            admin.sendSystemMessage(Component.literal("§c邮件发布失败：" + failure.getMessage()));
        }
    }

    private static void deliverPendingMailToPlayer(ServerPlayer player) {
        UUID playerUuid = player.getUUID();
        String playerName = player.getName().getString();
        for (MailRecord record : MailStorage.loadAll()) {
            if (!record.isActive()) continue;
            if (!record.shouldSendTo(playerName)) continue;
            if (record.hasDeliveredPlayer(playerUuid, playerName)) continue;

            com.kghua.npcai.service.MailService.deliverRecord(record, playerUuid, playerName);
        }
    }

    /** 被小脑补偿发放结果（游戏内管理端与网站端 webbridge compensation.send 共用） */
    public record CompensationSendResult(boolean ok, boolean queued, String name, String message) {}

    /**
     * 发放被小脑补偿：优先通过 UUID 邮箱直接投递（支持在线与离线）；若邮箱未就绪则挂起待上线重试。
     */
    public static CompensationSendResult sendCompensation(MinecraftServer server, UUID targetUuid, int beCount) {
        return new CompensationSendResult(false, false, "", "补偿请求必须提供稳定 operationId，请升级网站");
    }

    public static CompensationSendResult sendCompensation(MinecraftServer server, UUID targetUuid, int beCount,
                                                           String operationId) {
        if (operationId == null || operationId.isBlank() || operationId.length() > 256)
            return new CompensationSendResult(false, false, "", "补偿请求缺少稳定 operationId");
        CompensationSettings s = CompensationSettingsStore.getSettings();
        if (targetUuid == null || beCount < 0)
            return new CompensationSendResult(false, false, "", "补偿收件人或次数无效");
        for (CompensationPending legacy : CompensationSettingsStore.getPending()) {
            if (targetUuid.equals(legacy.uuid)) {
                retainLegacyCompensation(legacy);
                return new CompensationSendResult(false, false, legacy.playerName,
                    "存在升级前未确认补偿，请先核对原投递，不能通过新操作ID重复发奖");
            }
        }
        try {
            var existing = MailBridge.deliveryStore().find("compensation:" + operationId, targetUuid);
            if (existing != null) {
                String expected = "由于您被小脑" + beCount + "次，特此补偿以下奖励。领取期限为永久。";
                if (!existing.payload().content().equals(expected))
                    return new CompensationSendResult(false, false, "", "补偿操作ID参数冲突，禁止换键绕过");
                boolean delivered = MailBridge.retry("compensation:" + operationId, targetUuid);
                return new CompensationSendResult(true, !delivered, existing.payload().gameId(),
                    delivered ? "原补偿投递已完成" : "原补偿投递保留待重试/核对");
            }
        } catch (java.io.IOException failure) {
            return new CompensationSendResult(false, false, "", "原补偿意图不可读，已拒绝新投递");
        }
        if (s.isEmpty()) {
            return new CompensationSendResult(false, false, "", "补偿内容未设置（身份卡/抽奖次数都为0），请先填写补偿内容");
        }
        ServerPlayer target = server.getPlayerList().getPlayer(targetUuid);
        String name = target != null
            ? target.getName().getString()
            : CerebellumStorage.getBeCerebellumedName(targetUuid);
        if (name == null || name.isBlank()) {
            name = targetUuid.toString().substring(0, 8);
        }
        String operation = "compensation:" + operationId;
        // Freeze parameters on the first accepted operation; later settings edits cannot change a retry.
        try {
            var store = MailBridge.deliveryStore();
            if (store.find(operation, targetUuid) == null) {
                MailBridge.validateAttachments(s.toCardsArray());
                store.prepare(new com.kghua.npcai.mailbridge.MailDeliveryStore.Payload(operation, targetUuid, name,
                    "系统", "被小脑补偿！", "由于您被小脑" + beCount + "次，特此补偿以下奖励。领取期限为永久。",
                    0, 0, s.toCardsArray(), s.getLottery(), 0, ""));
            }
            boolean delivered = MailBridge.retry(operation, targetUuid);
            return new CompensationSendResult(true, !delivered, name, delivered
                ? "补偿邮件已完成投递" : "补偿投递意图已持久保存，将自动重试（不确定任务需核对）");
        } catch (java.io.IOException | RuntimeException failure) {
            LOGGER.error("Failed persisting compensation intent for {}", targetUuid, failure);
            return new CompensationSendResult(false, false, name, "补偿意图保存失败，未确认投递，请保留原操作核对/重试");
        }
    }

    /**
     * 自动补偿检查（09-01 改版）：被脑次数 ≥ 阈值且今天还没发过 → 发一次补偿邮件。
     * 一天只触发一次（deliveredDates 记录 uuid → 日期，跨天重置，与被脑榜每日清空联动）；
     * 被脑 4 次（阈值 2 时）不会额外再发第二次，第二天被脑榜清零重新计数后再达阈值又发。
     * 阈值 &lt;=0 关闭自动发放。被脑计数写入点（DeathEventHandler 两处 + JOIN 兜底）调用，幂等。
     */
    public static void checkAutoCompensation(MinecraftServer server, UUID uuid) {
        if (uuid == null || server == null) return;
        int threshold = CompensationSettingsStore.getSettings().getAutoThreshold();
        if (threshold <= 0) return;
        int count = CerebellumStorage.getBeCerebellumedCount(uuid);
        if (count < threshold) return;
        if (CompensationSettingsStore.isDeliveredToday(uuid)) return;
        String dailyOperation = "auto:" + java.time.LocalDate.now() + ":" + uuid;
        try {
            var existing = MailBridge.deliveryStore().find("compensation:" + dailyOperation, uuid);
            if (existing != null) {
                // The first threshold crossing fixes today's compensation; a later death count does
                // not mutate its parameters or invent a second reward operation.
                MailBridge.retry("compensation:" + dailyOperation, uuid);
                CompensationSettingsStore.markDelivered(uuid);
                return;
            }
        } catch (java.io.IOException failure) {
            LOGGER.error("Daily compensation intent unavailable; refusing replacement operation for {}", uuid, failure);
            return;
        }
        CompensationSendResult r = sendCompensation(server, uuid, count, dailyOperation);
        if (r.ok()) {
            CompensationSettingsStore.markDelivered(uuid);
            LOGGER.info("自动补偿：{} 被脑 {} 次（阈值 {}）已发补偿邮件（今日仅一次）",
                r.name(), count, threshold);
        }
    }

    private static void retainLegacyCompensation(CompensationPending pending) {
        try {
            String snapshot = pending.toJson().toString();
            String operation = "legacy-compensation:" + com.kghua.npcai.mailbridge.MailDeliveryStore.parametersDigest(snapshot);
            MailBridge.deliveryStore().reconcile(new com.kghua.npcai.mailbridge.MailDeliveryStore.Payload(operation,
                pending.uuid, pending.playerName, "系统", "被小脑补偿！", "旧补偿投递结果需要人工核对", 0, 0,
                pending.cards, pending.lottery, 0, ""), "Legacy compensation lacks durable mailbox receipt");
        } catch (java.io.IOException | RuntimeException failure) {
            LOGGER.error("Retained unresolved legacy compensation for {}", pending.uuid, failure);
        }
    }

    /** 确保小脑榜计分板存在（服务器启动时创建，无需等死亡事件） */
    private static void ensureCerebellumObjectives(MinecraftServer server) {
        try {
            var scoreboard = server.getScoreboard();
            if (scoreboard.getObjective("kgxnbang") == null) {
                scoreboard.addObjective("kgxnbang", net.minecraft.world.scores.criteria.ObjectiveCriteria.DUMMY,
                    net.minecraft.network.chat.Component.literal("小脑榜"),
                    net.minecraft.world.scores.criteria.ObjectiveCriteria.RenderType.INTEGER, false, null);
            }
            if (scoreboard.getObjective("kgxnbang_punish") == null) {
                scoreboard.addObjective("kgxnbang_punish", net.minecraft.world.scores.criteria.ObjectiveCriteria.DUMMY,
                    net.minecraft.network.chat.Component.literal("小脑惩罚次数"),
                    net.minecraft.world.scores.criteria.ObjectiveCriteria.RenderType.INTEGER, false, null);
            }
        } catch (Exception e) {
            LOGGER.error("Failed to ensure cerebellum objectives", e);
        }
    }

    private static void sendContributionsTo(ServerPlayer player) {
        try {
            List<Contribution> all = ContributionStorage.loadAll();
            int remaining = ContributionStorage.getRemainingLikes(player.getUUID());
            List<String> likedIds = new ArrayList<>();
            for (Contribution c : all) {
                if (ContributionStorage.hasLiked(player.getUUID(), c.getId())) {
                    likedIds.add(c.getId().toString());
                }
            }
            ServerPlayNetworking.send(player, new SyncContributionsPacket(all, remaining, likedIds));
        } catch (Exception e) {
            LOGGER.error("Failed to sync contributions", e);
        }
    }

    /** 构建奖励摘要文本（全部为0返回空字符串） */
    public static String buildRewardSummary(int[] cards, int lottery) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 4 && i < cards.length; i++) {
            if (cards[i] > 0) {
                sb.append(ContributionRewardSettings.CARD_LABELS[i]).append("×").append(cards[i]).append(" ");
            }
        }
        if (lottery > 0) {
            sb.append("抽奖次数×").append(lottery);
        }
        return sb.toString().trim();
    }

    /**
     * 发放投稿奖励。3.0.0（09-29）起转交 {@link com.kghua.npcai.service.RewardGranter}
     * ——与邮件奖励共用同一条发卡路径（走作者 API，不再直连 SRE 的 ProgressionDataManager）；
     * 「抽奖次数」在新抽奖系统里已不存在，只记日志不再发放。
     */
    public static void grantReward(ServerPlayer player, int[] cards, int lottery) {
        try {
            com.kghua.npcai.service.RewardGranter.grantCards(player, cards);
            com.kghua.npcai.service.RewardGranter.noteLegacyLottery(player, lottery);
        } catch (Exception e) {
            LOGGER.error("Failed to grant contribution reward to {}", player.getName().getString(), e);
        }
    }

    /**
     * 每期每分区（角色/修饰符）点赞前三名的固定 K币奖励（10-08 拍板 50/30/20）。
     * 10-26 修正：旧值误写 50_000/30_000/20_000（把「50K币」当成五万）——按用户口径
     * 「N K币 = 字面 N，K 不是千倍乘数」改为 50/30/20；已发错的第 6 期由运营单独更正。
     */
    private static final int[] CONTRIBUTION_PLACE_KCOINS = {50, 30, 20};

    /**
     * 自动结算所有已结束且未结算的投稿期（服务器启动时与每60秒检测调用）。
     * 每期时间一到自动结算：各分区（角色/修饰符）点赞前三名获得固定 K币奖励。
     */
    private static void autoSettleContributionPeriods(MinecraftServer server) {
        try {
            int current = Contribution.getCurrentPeriod();
            for (int p = 1; p < current; p++) {
                if (!ContributionRewardStorage.isSettled(p)) {
                    settleContributionPeriod(server, p);
                }
            }
        } catch (Exception e) {
            LOGGER.error("Auto-settle contribution periods failed", e);
        }
    }

    /**
     * 结算某期投稿奖励（自动触发，幂等）。
     * 10-08 免审改版：按分区（角色/修饰符）分别取点赞前三名（同赞取投稿更早者在前），
     * 固定发放 50/30/20 K币（绿苹果严格分离：只走邮件 K币通道）。
     * 奖励以永久有效邮箱发送；在线立即投递，离线由 deliverPendingMailToPlayer 上线自动投递。
     */
    private static void settleContributionPeriod(MinecraftServer server, int period) {
        if (period >= Contribution.getCurrentPeriod()) return;
        if (ContributionRewardStorage.isSettled(period)) return;
        boolean allPersisted = true;
        String[] placeNames = {"一", "二", "三"};
        int granted = 0;
        for (String type : Contribution.TYPES) {
            List<Contribution> list = new ArrayList<>();
            for (Contribution c : ContributionStorage.loadAll()) {
                // 仅已发布作品参与排名，且按分区分别排名（旧版遗留未发布的不参与）
                if (c.getPeriod() == period && c.isApproved() && type.equals(c.getType())) list.add(c);
            }
            list.sort(java.util.Comparator.comparingInt(Contribution::getLikes).reversed()
                .thenComparingLong(Contribution::getCreatedAt));
            for (int i = 0; i < CONTRIBUTION_PLACE_KCOINS.length && i < list.size(); i++) {
                Contribution c = list.get(i);
                int kcoins = CONTRIBUTION_PLACE_KCOINS[i];
                // 永久有效邮箱（endAt=0 无结束时间）：K币随邮件发放（投递时上行 mail.reward 幂等入账）
                boolean persisted = persistRewardMail(server, c.getAuthorId(), c.getAuthorName(), "投稿高点赞奖励！",
                    "恭喜您投稿的作品成为本期【" + type + "】分区点赞热度第" + placeNames[i] + "名，"
                        + kcoins + " K币奖励已随本邮件发放！", kcoins,
                    "contribution-period:" + period + ":" + type + ":" + c.getId());
                allPersisted &= persisted;
                ServerPlayer target = server.getPlayerList().getPlayer(c.getAuthorId());
                if (target != null && persisted) {
                    target.sendSystemMessage(Component.literal(
                        "§6恭喜！你在第" + period + "期投稿【" + type + "】分区中获第" + placeNames[i] + "名，"
                            + kcoins + " K币奖励邮件发布已保存，投递/网站确认由持久队列继续处理"));
                }
                granted++;
            }
        }
        if (allPersisted) ContributionRewardStorage.markSettled(period);
        else LOGGER.error("第{}期奖励意图未全部保存，将保留未结算并使用同操作ID重试", period);
        LOGGER.info("第{}期投稿奖励发布处理，共{}名；全部持久保存={}", period, granted, allPersisted);
    }

    /** Legacy no-ID overload is retained for binary/source compatibility but rejects delivery. */
    public static void sendRewardMail(MinecraftServer server, String playerName, String title, String content) {
        sendRewardMail(server, playerName, title, content, 0);
    }

    /**
     * 发送永久奖励邮件（endAt=0 = 无结束时间，长期有效）。
     * 白名单单人投递；在线玩家立即投递，离线玩家下次上线时由 deliverPendingMailToPlayer 自动投递。
     * kcoins>0 时随邮件发放 K币：投递时上行 mail.reward → 网站 grantMailKreward（mail_id+game_id 幂等）。
     */
    public static void sendRewardMail(MinecraftServer server, String playerName, String title, String content, int kcoins) {
        LOGGER.error("Rejected reward mail without stable operation ID; caller must retain its business operation");
    }

    public static boolean sendRewardMail(MinecraftServer server, String playerName, String title,
                                         String content, int kcoins, String operationId) {
        return sendRewardMail(server, null, playerName, title, content, kcoins, operationId);
    }

    public static boolean sendRewardMail(MinecraftServer server, UUID authorUuid, String playerName, String title,
                                         String content, int kcoins, String operationId) {
        if (operationId == null || operationId.isBlank() || operationId.length() > 256) return false;
        return persistRewardMail(server, authorUuid, playerName, title, content, kcoins, "reward:" + operationId);
    }

    private static boolean persistRewardMail(MinecraftServer server, UUID explicitUuid, String playerName, String title,
                                              String content, int kcoins, String operation) {
        try {
            long now = System.currentTimeMillis();
            if (kcoins < 0 || kcoins > 100000) throw new IllegalArgumentException("Invalid reward coin amount");
            UUID id = UUID.nameUUIDFromBytes(operation.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            String digest = com.kghua.npcai.mailbridge.MailDeliveryStore.parametersDigest(
                operation.length() + ":" + operation + ":" + playerName.length() + ":" + playerName
                    + ":" + title.length() + ":" + title + ":" + content + ":" + kcoins);
            MailRecord record = MailStorage.get(id);
            if (record == null) {
                record = new MailRecord(id);
                record.setTitle(title);
                record.setContent(content);
                record.setSendMode(1);
                record.setPlayerNames(java.util.Collections.singletonList(playerName));
                record.setStartAt(now);
                record.setEndAt(0);
                record.setSentAt(now);
                record.setKcoins(kcoins);
            }
            if (!MailStorage.savePublication(record, "系统", digest)) return false;
            ServerPlayer online = server == null ? null
                : (explicitUuid != null ? server.getPlayerList().getPlayer(explicitUuid)
                    : server.getPlayerList().getPlayerByName(playerName));
            UUID targetUuid = explicitUuid != null ? explicitUuid
                : (online != null ? online.getUUID() : OfflineUuid.of(playerName));
            String canonicalName = online != null ? online.getName().getString() : playerName;
            com.kghua.npcai.service.MailService.deliverRecord(record, targetUuid, canonicalName);
            return true; // Publication, not website credit, is durable; retryPublished owns deferred recipients.
        } catch (Exception failure) {
            LOGGER.error("Failed to persist reward mail operation {}", operation, failure);
            return false;
        }
    }

    /** S3：数据来自共用单例（mainNpcData），entityId 已废弃恒 0。 */
    private static void sendNpcData(ServerPlayer player) {
        NpcData data = NpcDataManager.mainNpcData();
        ServerPlayNetworking.send(player, new SyncNpcDataPacket(
            0,
            data.getDisplayName(),
            data.getSkinName(),
            // 全局传送点：所有模型 NPC 共享互通
            TeleportPointStorage.getPoints()
        ));
    }


    /**
     * 构建小脑榜：以计分板为权威数据源（kgxnbang=当前次数, kgxnbang_punish=已受惩罚次数）。
     * 管理员可用 /scoreboard players set 指令实时修改，此处读取即实时反映。
     */
    private static List<SyncCerebellumSettingsPacket.CerebellumEntry> buildCerebellumLeaderboard(MinecraftServer server) {
        try {
            var scoreboard = server.getScoreboard();
            var currentObj = scoreboard.getObjective("kgxnbang");
            var punishObj = scoreboard.getObjective("kgxnbang_punish");

            // 玩家名 → UUID（在线优先，其次档案缓存）
            Map<String, UUID> uuidByName = new HashMap<>();
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                uuidByName.put(player.getName().getString(), player.getUUID());
            }

            // 从计分板读取所有分数条目（holder 名即玩家名）
            Map<String, Integer> currentScores = new HashMap<>();
            Map<String, Integer> punishScores = new HashMap<>();
            for (var holder : scoreboard.getTrackedPlayers()) {
                String holderName = holder.getScoreboardName();
                if (holderName == null || holderName.isEmpty()) continue;
                try {
                    if (currentObj != null) {
                        int s = scoreboard.getOrCreatePlayerScore(holder, currentObj).get();
                        if (s != 0) currentScores.put(holderName, s);
                    }
                } catch (Exception ignored) {
                }
                try {
                    if (punishObj != null) {
                        int s = scoreboard.getOrCreatePlayerScore(holder, punishObj).get();
                        if (s != 0) punishScores.put(holderName, s);
                    }
                } catch (Exception ignored) {
                }
            }

            // 合并所有玩家名
            Set<String> allNames = new HashSet<>();
            allNames.addAll(currentScores.keySet());
            allNames.addAll(punishScores.keySet());

            List<SyncCerebellumSettingsPacket.CerebellumEntry> entries = new ArrayList<>();
            for (String name : allNames) {
                UUID uuid = uuidByName.get(name);
                if (uuid == null) {
                    try {
                        var profileOpt = server.getProfileCache().get(name);
                        if (profileOpt.isPresent()) {
                            uuid = profileOpt.get().getId();
                        }
                    } catch (Exception ignored) {
                    }
                }
                if (uuid == null) {
                    // 3.2.4：三级解析兜底（在线/索引/离线 MD5）——与全链路口径一致；
                    // 原为裸名 MD5（nameUUIDFromBytes），既非离线 UUID 规则也查不到真数据
                    uuid = OfflineUuid.of(name);
                }
                entries.add(new SyncCerebellumSettingsPacket.CerebellumEntry(
                    uuid, name,
                    currentScores.getOrDefault(name, 0),
                    punishScores.getOrDefault(name, 0),
                    CerebellumStorage.getPendingCount(uuid),
                    CerebellumStorage.getCurrentRequired(uuid, CerebellumStorage.getSettings().getRequiredDeaths())));
            }
            entries.sort((a, b) -> {
                int cmp = Integer.compare(b.punishmentCount(), a.punishmentCount());
                if (cmp != 0) return cmp;
                return Integer.compare(b.currentCount(), a.currentCount());
            });
            return entries;
        } catch (Exception e) {
            LOGGER.error("Failed to build cerebellum leaderboard", e);
            return new ArrayList<>();
        }
    }

    /**
     * 构建被小脑统计（被脑次数降序，最多 30 条）：
     * 可怜之人方块（最可怜/次可怜/也可怜，取前 3）与补偿表单（最多 30 人）共用此数据。
     */
    private static List<SyncCerebellumSettingsPacket.BeCerebellumedEntry> buildBeCerebellumed(MinecraftServer server) {
        try {
            List<SyncCerebellumSettingsPacket.BeCerebellumedEntry> list = new ArrayList<>();
            for (Map.Entry<UUID, Integer> e : CerebellumStorage.getAllBeCerebellumedCounts().entrySet()) {
                UUID uuid = e.getKey();
                String name = CerebellumStorage.getBeCerebellumedName(uuid);
                if (name == null) {
                    ServerPlayer sp = server.getPlayerList().getPlayer(uuid);
                    if (sp != null) name = sp.getName().getString();
                }
                if (name == null) continue; // 无名字记录（旧数据）跳过
                list.add(new SyncCerebellumSettingsPacket.BeCerebellumedEntry(uuid, name, e.getValue()));
            }
            list.sort((a, b) -> Integer.compare(b.count(), a.count()));
            return list.size() > 30 ? new ArrayList<>(list.subList(0, 30)) : list;
        } catch (Exception e) {
            LOGGER.error("Failed to build be-cerebellumed stats", e);
            return new ArrayList<>();
        }
    }

    /**
     * 打开 NPC 管理端（S3：模型 NPC 体系）。
     * 数据来自共用单例 {@link NpcDataManager#mainNpcData()}（所有模型 NPC 共用一份数据），
     * entityId 已废弃恒 0；坐标显示为被右键的模型方块位置。
     */
    public static void openAdminScreen(ServerPlayer player, net.minecraft.core.BlockPos pos) {
        NpcData data = NpcDataManager.mainNpcData();
        ServerPlayNetworking.send(player, new OpenNpcAdminPacket(
            0,
            data.getDisplayName(),
            data.getSkinName(),
            pos.getX(), pos.getY(), pos.getZ(),
            data.getFollowMode().ordinal(),
            data.getViewMode().ordinal(),
            data.getScale(),
            data.getHeldItem(),
            // 全局传送点：所有模型 NPC 共享互通
            TeleportPointStorage.getPoints(),
            data.getRoamX(), data.getRoamY(), data.getRoamZ(), data.getRoamRadius()
        ));
        ServerPlayNetworking.send(player, new SyncCompensationRulesPacket(CompensationStorage.getAll()));
        ServerPlayNetworking.send(player, new SyncCompensationSettingsPacket(CompensationSettingsStore.getSettings()));
        // 测试角色列表（「测试设置」页签）
        ServerPlayNetworking.send(player, com.kghua.npcai.service.TestRoleService.buildSyncPacket());
        ServerPlayNetworking.send(player, new SyncCerebellumSettingsPacket(
            CerebellumStorage.getSettings(), buildCerebellumLeaderboard(player.getServer()), buildBeCerebellumed(player.getServer())));
    }
}
