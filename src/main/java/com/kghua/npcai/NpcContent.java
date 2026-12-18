package com.kghua.npcai;

import net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import static com.kghua.npcai.NpcAiMod.*;

public final class NpcContent {
    private NpcContent() {}

    public static void register() {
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
    }
}
