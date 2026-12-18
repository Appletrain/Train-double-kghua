package com.kghua.npcai.mailbridge;

import com.kghua.npcai.NpcAiMod.CompensationSendResult;
import com.kghua.npcai.NpcAiMod;
import com.kghua.npcai.data.CompensationSettingsStore;
import com.kghua.npcai.data.CompensationStorage;
import com.kghua.npcai.data.MailBindingStorage;
import com.kghua.npcai.data.MailStorage;
import com.kghua.npcai.data.Questionnaire;
import com.kghua.npcai.data.QuestionnaireStorage;
import com.kghua.npcai.network.BindMailQuestionnairePacket;
import com.kghua.npcai.network.DeleteMailPacket;
import com.kghua.npcai.network.OpenMailboxPacket;
import com.kghua.npcai.network.RequestMailsPacket;
import com.kghua.npcai.network.SaveCompensationRulesPacket;
import com.kghua.npcai.network.SaveCompensationSettingsPacket;
import com.kghua.npcai.network.SendCompensationPacket;
import com.kghua.npcai.network.SendMailPacket;
import com.kghua.npcai.network.SyncCompensationRulesPacket;
import com.kghua.npcai.network.SyncCompensationSettingsPacket;
import com.kghua.npcai.network.SyncMailBindingPacket;
import com.kghua.npcai.network.SyncMailsPacket;
import java.util.UUID;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import static com.kghua.npcai.NpcAiMod.LOGGER;
import static com.kghua.npcai.NpcAiMod.isNpcAdminOrOp;
import static com.kghua.npcai.mailbridge.NpcMailRewards.sendCompensation;

public final class NpcMailRequests {
    private NpcMailRequests() {}

    public static void register() {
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
    }

    /** 问卷绑定对应的问卷标题（用于同步给客户端显示按钮文本） */
    public static String bindingTitle(String questionnaireId) {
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
}
