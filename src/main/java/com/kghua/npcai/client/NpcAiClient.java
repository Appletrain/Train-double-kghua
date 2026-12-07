package com.kghua.npcai.client;

import com.kghua.npcai.NpcAiMod;
import com.kghua.npcai.client.config.NpcAiClientConfig;
import com.kghua.npcai.client.renderer.CerebellumBoardRenderer;
import com.kghua.npcai.client.renderer.KcardCabinetRenderer;
import com.kghua.npcai.client.screen.*;
import com.kghua.npcai.data.Questionnaire;
import com.kghua.npcai.data.MailRecord;
import com.kghua.npcai.network.*;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

public class NpcAiClient implements ClientModInitializer {
    // 地图组成员按键：默认X键，打开传送点分类弹窗
    private static final net.minecraft.client.KeyMapping OPEN_TELEPORT_KEY = new net.minecraft.client.KeyMapping(
        "key.western_cowboy.open_teleport",
        org.lwjgl.glfw.GLFW.GLFW_KEY_X,
        "key.categories.western_cowboy");

    @Override
    public void onInitializeClient() {
        NpcAiMod.LOGGER.info("NPC AI client initializing...");
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> ClientCache.clear());

        // S3：旧 NPC 实体渲染器随实体体系退役；模型 NPC 用 BER（下方注册）
        net.minecraft.client.renderer.blockentity.BlockEntityRenderers.register(NpcAiMod.CEREBELLUM_BOARD_BE, CerebellumBoardRenderer::new);
        // K卡展示柜（M5.5）：烘焙四边形柜体渲染 + 模型伸出格子的部分补命中（右键开 K 卡面板）
        net.minecraft.client.renderer.blockentity.BlockEntityRenderers.register(NpcAiMod.KCARD_DISPLAY_CABINET_BE, KcardCabinetRenderer::new);
        // 模型 NPC（S3）：烘焙四边形动画人物渲染（玩手机摸鱼.bbmodel → npc_model.txt）
        net.minecraft.client.renderer.blockentity.BlockEntityRenderers.register(NpcAiMod.NPC_MODEL_BE,
            com.kghua.npcai.client.renderer.NpcModelRenderer::new);

        ClientPlayNetworking.registerGlobalReceiver(OpenNpcChatPacket.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                ClientCache.setNpcAdmin(payload.isNpcAdmin());
                ClientCache.setOp(payload.isOp());
                context.client().setScreen(new CustomerChatScreen(payload.npcName(), payload.entityId(),
                    payload.playerUuid(), payload.mapGroupMember(),
                    payload.unreadMailCount(), payload.unfilledQuestionnaireCount()));
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(OpenNpcAdminPacket.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                NpcAdminScreen screen = new NpcAdminScreen(payload.entityId());
                screen.setData(payload.displayName(), payload.skinName(), payload.teleportPoints());
                // S3：设置页签（名称/皮肤/坐标/跟随/视角/缩放/活动范围）已随旧实体体系退役，
                // OpenNpcAdminPacket 保留这些字段但不再消费（协议字段后续可随大版本清理）。
                context.client().setScreen(screen);
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(SyncNpcDataPacket.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                if (context.client().screen instanceof TeleportScreen screen && screen.getEntityId() == payload.entityId()) {
                    screen.setTeleportPoints(payload.teleportPoints());
                } else if (context.client().screen instanceof MapTeleportEditScreen editScreen) {
                    editScreen.setTeleportPoints(payload.teleportPoints());
                } else if (context.client().screen instanceof NpcAdminScreen adminScreen && adminScreen.getEntityId() == payload.entityId()) {
                    adminScreen.setData(payload.displayName(), payload.skinName(), payload.teleportPoints());
                }
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(SyncQuestionnairesPacket.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                if (context.client().screen instanceof NpcAdminScreen screen) {
                    screen.setQuestionnaires(payload.questionnaires());
                } else if (context.client().screen instanceof MailBindScreen screen) {
                    screen.setQuestionnaires(payload.questionnaires());
                } else if (context.client().screen instanceof PlayerQuestionnaireScreen screen) {
                    screen.setQuestionnaires(payload.questionnaires());
                } else if (context.client().screen instanceof QuestionnaireDetailScreen screen) {
                    screen.updateQuestionnaire(payload.questionnaires());
                } else if (context.client().screen instanceof QuestionnaireResultScreen screen) {
                    screen.updateQuestionnaire(payload.questionnaires());
                }
            });
        });

        // 问卷绑定状态同步（管理端邮箱设置按钮显示当前绑定的问卷）
        ClientPlayNetworking.registerGlobalReceiver(SyncMailBindingPacket.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                ClientCache.setMailBinding(payload.questionnaireId(), payload.questionnaireTitle());
                if (context.client().screen instanceof NpcAdminScreen screen) {
                    screen.setMailBinding(payload.questionnaireId(), payload.questionnaireTitle());
                }
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(SyncPlayerListPacket.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                if (context.client().screen instanceof NpcAdminScreen screen) {
                    screen.setPlayerList(payload.players());
                }
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(SyncFeedbackPacket.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                if (context.client().screen instanceof NpcAdminScreen screen) {
                    screen.setFeedback(payload.entries());
                }
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(SyncMailsPacket.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                if (context.client().screen instanceof NpcAdminScreen screen) {
                    screen.setMails(payload.mails());
                }
            });
        });

        // 旧死亡补偿规则（死亡原因+指令）已废弃（补偿机制重制为被小脑补偿），不再接收同步

        ClientPlayNetworking.registerGlobalReceiver(SyncCompensationSettingsPacket.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                ClientCache.setCompensationSettings(payload.settings());
                if (context.client().screen instanceof NpcAdminScreen screen) {
                    screen.setCompensationSettings(payload.settings());
                }
            });
        });

        // 测试设置（3.4.29）：测试角色列表
        ClientPlayNetworking.registerGlobalReceiver(com.kghua.npcai.network.SyncTestRolesPacket.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                if (context.client().screen instanceof NpcAdminScreen screen) {
                    screen.setTestRoles(payload.entries());
                }
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(SyncCerebellumSettingsPacket.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                ClientCache.setCerebellumSettings(payload.settings());
                ClientCache.setCerebellumLeaderboard(payload.leaderboard());
                ClientCache.setBeCerebellumed(payload.beCerebellumed());
                if (context.client().screen instanceof NpcAdminScreen screen) {
                    screen.setCerebellumSettings(payload.settings());
                    screen.setCerebellumLeaderboard(payload.leaderboard());
                    screen.setBeCerebellumed(payload.beCerebellumed());
                }
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(SyncContributionsPacket.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                if (context.client().screen instanceof ContributionBrowseScreen screen) {
                    screen.setContributions(payload.contributions());
                    screen.setRemainingLikes(payload.remainingLikes());
                    screen.setLikedIds(payload.likedIds());
                } else if (context.client().screen instanceof NpcAdminScreen screen) {
                    screen.setContributions(payload.contributions());
                } else if (context.client().screen instanceof ContributionCategoryScreen screen) {
                    screen.setContributions(payload.contributions());
                } else if (context.client().screen instanceof ContributionSubmitScreen screen) {
                    screen.setContributions(payload.contributions());
                }
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(SyncContributionRewardsPacket.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                ClientCache.setContributionRewards(payload.settings());
                if (context.client().screen instanceof NpcAdminScreen screen) {
                    screen.setContributionRewards(payload.settings());
                }
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(SyncAiConfigPacket.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                ClientCache.setServerDefaultAiApiUrl(payload.defaultAiApiUrl());
                ClientCache.setMapGroupMember(payload.mapGroupMember());
                ClientCache.setNpcAdmin(payload.npcAdmin());
                ClientCache.setOp(payload.isOp());
            });
        });

        // 导出结果：保存到客户端本地的游戏文件夹（npctalltome/<子目录>/）
        // AI对话指令执行结果：对话界面打开时显示在界面内，否则落到游戏聊天
        ClientPlayNetworking.registerGlobalReceiver(ExecuteAiCommandResultPacket.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                if (CustomerChatScreen.showCommandResult(payload.message())) {
                    return;
                }
                net.minecraft.client.player.LocalPlayer player = context.client().player;
                if (player != null) {
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal(payload.message()));
                }
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(ExportResultPacket.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                try {
                    java.nio.file.Path dir = net.fabricmc.loader.api.FabricLoader.getInstance()
                        .getGameDir().resolve("npctalltome").resolve(payload.subDir());
                    java.nio.file.Files.createDirectories(dir);
                    java.nio.file.Path file = dir.resolve(payload.fileName());
                    java.nio.file.Files.writeString(file, payload.content(), java.nio.charset.StandardCharsets.UTF_8);
                    if (context.client().player != null) {
                        context.client().player.sendSystemMessage(
                            net.minecraft.network.chat.Component.literal("§a已保存到客户端：" + file));
                    }
                } catch (Exception e) {
                    NpcAiMod.LOGGER.error("Failed to save export locally", e);
                    if (context.client().player != null) {
                        context.client().player.sendSystemMessage(
                            net.minecraft.network.chat.Component.literal("§c导出保存失败"));
                    }
                }
            });
        });

        // 地图组成员按键（默认X）：请求服务端确认后打开传送点分类弹窗
        net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper.registerKeyBinding(OPEN_TELEPORT_KEY);
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (OPEN_TELEPORT_KEY.consumeClick()) {
                if (client.player == null) continue;
                // 对局进行中禁止传送（NPC管理员豁免）
                if (ClientCache.isGameInProgress() && !ClientCache.isNpcAdmin()) {
                    client.player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c游戏中无法使用传送"));
                    continue;
                }
                // 向服务端请求：确认地图组成员身份 + 查找NPC（不依赖本地缓存，管理员在线设置成员后也立即生效）
                ClientPlayNetworking.send(new com.kghua.npcai.network.RequestMapTeleportPacket());
            }
        });
        ClientPlayNetworking.registerGlobalReceiver(com.kghua.npcai.network.OpenMapTeleportPacket.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                if (!payload.isMember()) {
                    // 旧服务端或异常路径：明确提示而不是静默失败
                    if (context.client().player != null) {
                        context.client().player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                            "§c你不是地图组成员，无法使用传送面板（请管理员在管理界面添加）"));
                    }
                    return;
                }
                // S3：不再要求存在 NPC（npcEntityId/npcName 已废弃传 0/空串）——
                // 传送点本就是全局存储、所有模型 NPC 共享互通
                context.client().setScreen(new com.kghua.npcai.client.screen.TeleportCategoryScreen(
                    payload.npcEntityId(), payload.npcName()));
            });
        });

        // 称号状态同步：称号页打开时预填编辑框 + 刷新当前称号展示
        ClientPlayNetworking.registerGlobalReceiver(com.kghua.npcai.network.SyncTitlePacket.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                if (context.client().screen instanceof com.kghua.npcai.client.screen.TitleScreen ts) {
                    ts.applySync(payload);
                }
            });
        });

        // 网站方块右键（09-09 需求 4）：弹「是否前往列车小网站」确认屏（仿聊天链接确认交互），
        // 确认 → 调起系统浏览器打开列车小网站；取消/esc 关闭。
        // 09-14：确认屏抽到 WebsiteLink，与客户端补命中（WebsiteBlockClickHandler，模型伸出格子那部分）共用。
        ClientPlayNetworking.registerGlobalReceiver(OpenWebsiteConfirmPacket.TYPE, (payload, context) -> {
            context.client().execute(() -> WebsiteLink.openConfirmScreen(context.client()));
        });

        // 网站方块「点模型任意处都能跳转」（09-14）：模型 1:1 真实比例伸出 1×1 格子，
        // 原版射线打不到方块时由客户端补命中（仅准星 MISS 且右键按下瞬间判定）。
        WebsiteBlockClickHandler.register();

        // K卡展示柜补命中（M5.5）：准星 MISS 或柜子求交更近时接管右键 → C2S open
        //（服务端 KcardSummonService.openPanel；命中柜子本体则让路给原版 useWithoutItem 路径）。
        KcardCabinetClickHandler.register();

        // 模型 NPC 补命中（S3）：动画四肢/手机伸出选中盒的部分右键没反应 → 用同一套动画求值
        // 做射线求交，命中发 NpcInteractC2S（服务端 NpcPanelService.dispatch 与基部命中同一入口）。
        NpcModelClickHandler.register();

        // 快捷竞猜面板（09-09 需求 5）：网站 predict.panel → 服务端转发 OpenGuessingPanelPacket →
        // 目标玩家弹半透明面板（10s 倒计时/esc 退出/三选项），点选项后由面板自行发 C2S 下注
        ClientPlayNetworking.registerGlobalReceiver(com.kghua.npcai.network.OpenGuessingPanelPacket.TYPE, (payload, context) -> {
            context.client().execute(() -> {
                context.client().setScreen(new com.kghua.npcai.client.screen.GuessingPanelScreen(
                    payload.amount(), payload.balance(), payload.expireMs()));
            });
        });

        // 预加载客户端配置，确保缓存默认值并创建默认配置文件
        NpcAiClientConfig.getAiApiUrl();

        NpcAiMod.LOGGER.info("NPC AI client ready!");
    }
}
