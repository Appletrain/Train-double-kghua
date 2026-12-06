package com.kghua.npcai.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.kghua.npcai.NpcAiLog;
import com.kghua.npcai.data.MailBindingStorage;
import com.kghua.npcai.data.Questionnaire;
import com.kghua.npcai.data.QuestionnaireStorage;
import com.kghua.npcai.mailbridge.MailBridge;
import com.kghua.npcai.mailbridge.MailDeliveryStore;
import java.io.IOException;
import com.kghua.npcai.player.PlayerPendingTracker;
import com.kghua.npcai.webbridge.OfflineUuid;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 问卷服务（网站 questionnaire.* 与游戏内问卷互通）：
 * 存储走 QuestionnaireStorage，提交/绑定邮件逻辑与游戏内 SubmitQuestionnaireResponsePacket 完全一致。
 */
public final class QuestionnaireService {

    public static final int MAX_TITLE_LENGTH = 200;
    public static final int MAX_QUESTION_COUNT = 50;
    public static final int MAX_ANSWER_LENGTH = 2000;

    public record SubmissionOutcome(boolean mailSent) {}

    private QuestionnaireService() {}

    /** 玩家可见问卷列表（隐藏已填写的，与 RequestQuestionnairesPacket 同构） */
    public static JsonObject list(MinecraftServer server, String gameId) {
        UUID uuid = OfflineUuid.of(gameId);
        List<Questionnaire> all = QuestionnaireStorage.filterVisibleForPlayer(
            QuestionnaireStorage.loadAll(), uuid);
        JsonArray arr = new JsonArray();
        for (Questionnaire q : all) {
            arr.add(summaryJson(q, gameId));
        }
        JsonObject r = new JsonObject();
        r.add("questionnaires", arr);
        return r;
    }

    /** 问卷详情（玩家视角不含他人回答；admin 视角含全部回答） */
    public static JsonObject get(MinecraftServer server, String gameId, UUID qid, boolean admin)
        throws WebException {
        Questionnaire q = QuestionnaireStorage.get(qid);
        if (q == null) {
            throw new WebException("E_NOT_FOUND", "问卷不存在");
        }
        JsonObject o = summaryJson(q, gameId);
        o.add("questions", stringArray(q.getQuestions()));
        o.add("hints", stringArray(q.getHints()));
        if (admin) {
            JsonArray rs = new JsonArray();
            for (Questionnaire.Response resp : q.getResponses()) {
                rs.add(resp.toJson());
            }
            o.add("responses", rs);
        }
        return o;
    }

    /** 玩家提交问卷（含活跃窗口/题目匹配/UUID去重/持久化失败保护/绑定问卷发信，游戏与网站共用） */
    public static SubmissionOutcome submitValidated(MinecraftServer server,
                                                    UUID playerUuid,
                                                    String playerName,
                                                    UUID qid,
                                                    List<String> rawAnswers) throws WebException {
        if (qid == null || playerName == null || playerName.isBlank()) {
            throw new WebException("E_VALIDATION", "玩家或问卷参数无效");
        }
        Questionnaire q = QuestionnaireStorage.get(qid);
        if (q == null) {
            throw new WebException("E_NOT_FOUND", "问卷不存在");
        }
        if (!q.isActive()) {
            throw new WebException("E_VALIDATION", "问卷尚未开始或已过期");
        }
        UUID resolvedUuid = playerUuid != null ? playerUuid : OfflineUuid.of(playerName);
        if (q.hasResponded(resolvedUuid, playerName)) {
            throw new WebException("E_VALIDATION", "你已经填写过这份问卷了");
        }
        List<String> normalizedAnswers = validateAnswers(q, rawAnswers);
        // Snapshot the reward intent BEFORE the answer commit. Its gate prevents sending until the
        // response exists; retryPending works even after unbinding/deleting the current template.
        try {
            prepareBoundReward(q, resolvedUuid, playerName, false);
        } catch (IOException | RuntimeException failure) {
            throw new WebException("E_INTERNAL", "奖励投递意图保存失败，问卷尚未提交，请稍后重试");
        }
        if (!QuestionnaireStorage.addResponse(qid, resolvedUuid, playerName, normalizedAnswers)) {
            throw new WebException("E_INTERNAL", "问卷保存失败，请稍后重试");
        }
        PlayerPendingTracker.clearQuestionnairePending(resolvedUuid, qid);
        boolean mailSent = false;
        try {
            mailSent = retryBoundReward(q, resolvedUuid, playerName);
        } catch (IOException | RuntimeException failure) {
            NpcAiLog.LOGGER.error("Answer saved; reward intent retained for independent retry", failure);
        }
        return new SubmissionOutcome(mailSent);
    }

    private static String rewardOperation(UUID qid) { return "questionnaire:" + qid; }

    private static void prepareBoundReward(Questionnaire q, UUID uuid, String name, boolean alreadyAnswered)
            throws IOException {
        MailBindingStorage.Binding binding = MailBindingStorage.get();
        if (!binding.questionnaireId.equals(q.getId().toString()) || binding.hasMailed(uuid, name)) return;
        String operation = rewardOperation(q.getId());
        MailDeliveryStore store = MailBridge.deliveryStore();
        if (store.find(operation, uuid) != null) return; // Frozen template survives later template edits.
        for (MailDeliveryStore.Intent intent : store.snapshot()) {
            if (intent.payload().operationId().equals(operation)
                    && intent.payload().gameId().equalsIgnoreCase(name)) return;
        } // A later name index must not turn one answered player into a second recipient.
        MailBridge.validateAttachments(binding.cards);
        MailDeliveryStore.Payload payload = new MailDeliveryStore.Payload(operation, uuid, name, "系统",
            binding.title, binding.content, 0, binding.endAt, binding.cards, binding.lotteryCount, 0,
            q.getId().toString());
        if (alreadyAnswered && binding.deliveryVersion == 0) {
            store.reconcile(payload, "Legacy questionnaire response has no trustworthy delivery receipt");
        } else {
            store.prepare(payload);
        }
    }

    private static boolean retryBoundReward(Questionnaire q, UUID uuid, String name) throws IOException {
        MailDeliveryStore.Intent intent = MailBridge.deliveryStore().find(rewardOperation(q.getId()), uuid);
        if (intent == null) return false;
        boolean delivered = MailBridge.retry(rewardOperation(q.getId()), uuid);
        if (delivered) {
            MailBindingStorage.Binding binding = MailBindingStorage.get();
            if (binding.questionnaireId.equals(q.getId().toString()) && !binding.hasMailed(uuid, name)) {
                MailBindingStorage.Binding candidate = binding.copy();
                candidate.markMailed(uuid, name);
                if (!MailBindingStorage.replace(candidate))
                    NpcAiLog.LOGGER.warn("Reward delivered; binding projection write failed, durable intent retained");
            }
        }
        return delivered;
    }

    /** Login/tick recovery does not resubmit answers and does not require the questionnaire to remain active. */
    public static void retryPendingRewards() {
        try {
            MailBindingStorage.Binding binding = MailBindingStorage.get();
            if (!binding.questionnaireId.isBlank()) {
                Questionnaire q = QuestionnaireStorage.get(UUID.fromString(binding.questionnaireId));
                if (q != null) {
                    for (Questionnaire.Response response : q.getResponses()) {
                        if (response.playerName == null || response.playerName.isBlank()) continue;
                        // A new binding is not a retroactive reward campaign. Old bindings remain uncertain.
                        if (binding.deliveryVersion > 0 && response.respondedAt < binding.boundAt) continue;
                        UUID uuid = response.playerUuid != null ? response.playerUuid : OfflineUuid.of(response.playerName);
                        prepareBoundReward(q, uuid, response.playerName, true);
                    }
                }
            }
        } catch (IOException | RuntimeException failure) {
            NpcAiLog.LOGGER.error("Failed preparing pending questionnaire rewards; no answers were removed", failure);
        }
        MailBridge.retryPending();
    }

    public static void validateDefinition(String title, List<String> questions, long startAt, long endAt)
            throws WebException {
        if (title == null || title.trim().isEmpty()) {
            throw new WebException("E_VALIDATION", "问卷标题不能为空");
        }
        if (title.trim().length() > MAX_TITLE_LENGTH) {
            throw new WebException("E_VALIDATION", "问卷标题过长（最多 " + MAX_TITLE_LENGTH + " 字）");
        }
        if (questions == null || questions.isEmpty()) {
            throw new WebException("E_VALIDATION", "问卷至少需要包含 1 个问题");
        }
        if (questions.size() > MAX_QUESTION_COUNT) {
            throw new WebException("E_VALIDATION", "问卷问题数量过多（最多 " + MAX_QUESTION_COUNT + " 题）");
        }
        for (int i = 0; i < questions.size(); i++) {
            String qText = questions.get(i);
            if (qText == null || qText.trim().isEmpty()) {
                throw new WebException("E_VALIDATION", "第 " + (i + 1) + " 题内容不能为空");
            }
        }
        if (startAt > 0 && endAt > 0 && endAt < startAt) {
            throw new WebException("E_VALIDATION", "问卷结束时间不能早于开始时间");
        }
    }

    public static List<String> validateAnswers(Questionnaire q, List<String> rawAnswers) throws WebException {
        int expected = q.getQuestions().size();
        if (rawAnswers == null || rawAnswers.size() != expected) {
            throw new WebException("E_VALIDATION", "回答数量与题目数量不匹配（应为 " + expected + " 题）");
        }
        List<String> normalized = new ArrayList<>(expected);
        for (int i = 0; i < expected; i++) {
            String ans = rawAnswers.get(i);
            String safe = ans == null ? "" : ans;
            if (safe.length() > MAX_ANSWER_LENGTH) {
                throw new WebException("E_VALIDATION", "第 " + (i + 1) + " 题回答过长（最多 " + MAX_ANSWER_LENGTH + " 字）");
            }
            normalized.add(safe);
        }
        return normalized;
    }

    /** 玩家提交问卷（含绑定问卷自动发邮件，与 SubmitQuestionnaireResponsePacket 同构） */
    public static JsonObject submit(MinecraftServer server, String gameId, UUID qid, List<String> answers)
        throws WebException {
        SubmissionOutcome outcome = submitValidated(server, OfflineUuid.of(gameId), gameId, qid, answers);
        JsonObject r = new JsonObject();
        r.addProperty("submitted", true);
        r.addProperty("mailSent", outcome.mailSent());
        return r;
    }

    /** 管理员创建问卷（与 CreateQuestionnairePacket 同构） */
    public static JsonObject create(MinecraftServer server, String title, List<String> questions,
            List<String> hints, long startAt, long endAt) throws WebException {
        validateDefinition(title, questions, startAt, endAt);
        Questionnaire q = new Questionnaire(UUID.randomUUID());
        q.setTitle(title.trim());
        q.setQuestions(questions);
        q.setHints(hints == null ? new ArrayList<>() : hints);
        q.setStartAt(startAt);
        q.setEndAt(endAt);
        q.setCreatedAt(System.currentTimeMillis());
        if (!QuestionnaireStorage.save(q)) {
            throw new WebException("E_INTERNAL", "问卷保存失败");
        }
        JsonObject r = new JsonObject();
        r.addProperty("created", true);
        r.addProperty("id", q.getId().toString());
        return r;
    }

    /** 管理员删除问卷（与 DeleteQuestionnairePacket 同构） */
    public static JsonObject delete(MinecraftServer server, UUID qid) {
        QuestionnaireStorage.delete(qid);
        JsonObject r = new JsonObject();
        r.addProperty("deleted", true);
        return r;
    }

    /** 管理员导出问卷（与 ExportQuestionnairePacket 同构：发回 markdown） */
    public static JsonObject export(MinecraftServer server, UUID qid) throws WebException {
        Questionnaire q = QuestionnaireStorage.get(qid);
        if (q == null) {
            throw new WebException("E_NOT_FOUND", "问卷不存在");
        }
        String[] result = QuestionnaireStorage.exportToMarkdownText(q);
        if (result == null) {
            throw new WebException("E_INTERNAL", "问卷导出失败");
        }
        JsonObject r = new JsonObject();
        r.addProperty("fileName", result[0]);
        r.addProperty("content", result[1]);
        return r;
    }

    // ---------- 工具 ----------

    private static JsonObject summaryJson(Questionnaire q, String viewerName) {
        JsonObject o = new JsonObject();
        o.addProperty("id", q.getId().toString());
        o.addProperty("title", q.getTitle());
        o.addProperty("startAt", q.getStartAt());
        o.addProperty("endAt", q.getEndAt());
        o.addProperty("createdAt", q.getCreatedAt());
        o.addProperty("active", q.isActive());
        UUID viewerUuid = (viewerName == null || viewerName.isBlank()) ? null : OfflineUuid.of(viewerName);
        o.addProperty("responded", viewerName != null && q.hasResponded(viewerUuid, viewerName));
        return o;
    }

    private static JsonArray stringArray(List<String> list) {
        JsonArray arr = new JsonArray();
        for (String s : list) arr.add(s);
        return arr;
    }
}
