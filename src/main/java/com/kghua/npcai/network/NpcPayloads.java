package com.kghua.npcai.network;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;

public final class NpcPayloads {
    private NpcPayloads() {}

    public static void register() {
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
}
