package com.kghua.npcai.server;

import com.kghua.npcai.NpcAiMod;
import com.kghua.npcai.data.FeedbackEntry;
import com.kghua.npcai.data.FeedbackStorage;
import com.kghua.npcai.data.Questionnaire;
import com.kghua.npcai.data.QuestionnaireStorage;
import com.kghua.npcai.network.CreateQuestionnairePacket;
import com.kghua.npcai.network.DeleteQuestionnairePacket;
import com.kghua.npcai.network.ExportFeedbackPacket;
import com.kghua.npcai.network.ExportQuestionnairePacket;
import com.kghua.npcai.network.ExportResultPacket;
import com.kghua.npcai.network.HideQuestionnairePacket;
import com.kghua.npcai.network.RequestFeedbackPacket;
import com.kghua.npcai.network.RequestQuestionnairesPacket;
import com.kghua.npcai.network.SubmitFeedbackPacket;
import com.kghua.npcai.network.SubmitQuestionnaireResponsePacket;
import com.kghua.npcai.network.SyncFeedbackPacket;
import com.kghua.npcai.network.SyncQuestionnairesPacket;
import com.kghua.npcai.player.PlayerPendingTracker;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerPlayer;
import static com.kghua.npcai.NpcAiMod.isNpcAdminOrOp;

public final class NpcFeedbackRequests {
    private NpcFeedbackRequests() {}

    public static void register() {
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
    }

    private static String formatFeedbackTime(long millis) {
        return LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(millis), java.time.ZoneId.of("Asia/Shanghai"))
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
    }

    private static void syncQuestionnaires(ServerPlayer player) {
        ServerPlayNetworking.send(player, new SyncQuestionnairesPacket(QuestionnaireStorage.loadAll()));
    }
}
