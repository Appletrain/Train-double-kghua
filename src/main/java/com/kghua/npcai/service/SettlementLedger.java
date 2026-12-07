package com.kghua.npcai.service;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kghua.npcai.NpcAiLog;
import com.kghua.npcai.data.AtomicFiles;
import com.kghua.npcai.data.NpcAiPaths;
import com.kghua.npcai.webbridge.WebException;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * World-scoped write-ahead ledger. A failed/ambiguous asset API call is NOT evidence of no write.
 * Only preflight failures may be automatically aborted; uncertain writes require reconciliation.
 * Committed keys are retained without a time/count based eviction policy.
 */
public final class SettlementLedger {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public enum Status { IN_PROGRESS, COMMITTED, NEEDS_RECONCILIATION }
    public enum BeginOutcome { PROCEED, DUPLICATE }

    public static final class Entry {
        public String key;
        public String operation;
        public String settleId;
        public String digest;
        public String status;
        public long createdAt;
        public long updatedAt;
        public String note;
        // Version 1 records have no parameters/phase; their digests and dedup keys stay valid.
        public String parameters;
        public String phase;
        public boolean mutationAttempted;
        public String progress;
    }

    private static final Map<String, Entry> ENTRIES = new LinkedHashMap<>();
    private static boolean loaded;
    private static String loadFailure;
    private static String writeFailure;
    private static volatile long generation;

    static {
        NpcAiPaths.registerResetHook(SettlementLedger::resetCache);
    }

    private SettlementLedger() {}

    private static Path file() {
        return NpcAiPaths.resolve("settlement_ledger.json");
    }

    private static synchronized void resetCache() {
        generation++;
        ENTRIES.clear();
        loaded = false;
        loadFailure = null;
        writeFailure = null;
    }

    public static String opKey(String operation, String settleId) {
        return operation + ":" + settleId;
    }

    public static void requireSettleId(String settleId) throws WebException {
        if (settleId == null || settleId.isBlank() || settleId.length() > 128) {
            throw new WebException("E_VALIDATION", "缺少或无效的 settleId（必须是稳定业务键）");
        }
    }

    public static synchronized BeginOutcome begin(String operation, String settleId, String digest) throws WebException {
        return begin(operation, settleId, digest, "");
    }

    private static synchronized BeginOutcome begin(String operation, String settleId, String digest,
            String parameters) throws WebException {
        requireSettleId(settleId);
        if (operation == null || !operation.matches("[a-z]+\\.[a-z]+")
                || digest == null || !digest.matches("[0-9a-f]{64}")) {
            throw new WebException("E_VALIDATION", "缺少结算操作或参数摘要");
        }
        ensureWritable();
        String key = opKey(operation, settleId);
        Entry existing = ENTRIES.get(key);
        if (existing != null) {
            if (!existing.digest.equals(digest)) {
                throw new WebException("E_VALIDATION", "settleId 参数摘要不一致，拒绝重放");
            }
            if (Status.COMMITTED.name().equals(existing.status)) return BeginOutcome.DUPLICATE;
            throw new WebException("E_CONFLICT", "该结算单处于未完结状态(" + existing.status + ")，需人工核对，勿更换 settleId 重试");
        }
        Entry entry = new Entry();
        entry.key = key;
        entry.operation = operation;
        entry.settleId = settleId;
        entry.digest = digest;
        entry.status = Status.IN_PROGRESS.name();
        entry.createdAt = entry.updatedAt = System.currentTimeMillis();
        entry.note = "";
        entry.parameters = parameters;
        entry.phase = "preflight";
        entry.progress = "preflight";
        Map<String, Entry> candidate = snapshot();
        candidate.put(key, entry);
        persistAndPublish(candidate);
        return BeginOutcome.PROCEED;
    }

    public static synchronized void commit(String operation, String settleId, String note) throws WebException {
        ensureWritable();
        String key = opKey(operation, settleId);
        Entry current = ENTRIES.get(key);
        if (current == null || !Status.IN_PROGRESS.name().equals(current.status)) {
            throw new WebException("E_CONFLICT", "结算账本不在可提交状态");
        }
        Map<String, Entry> candidate = snapshot();
        Entry entry = candidate.get(key);
        entry.status = Status.COMMITTED.name();
        entry.updatedAt = System.currentTimeMillis();
        entry.phase = "committed";
        entry.note = note == null ? "" : note;
        try {
            persistAndPublish(candidate);
        } catch (WebException failure) {
            // Never publish COMMITTED on a failed write. The durable preceding intent blocks replay.
            markNeedsReconciliation(operation, settleId, "commit_failed; result=" + note);
            throw failure;
        }
    }

    /** Returns false on failed persistence; never removes a committed, uncertain, or attempted write. */
    public static synchronized boolean abortCleanly(String operation, String settleId) {
        try {
            ensureWritable();
            String key = opKey(operation, settleId);
            Entry entry = ENTRIES.get(key);
            if (entry == null) return true;
            if (!Status.IN_PROGRESS.name().equals(entry.status) || entry.mutationAttempted) return false;
            Map<String, Entry> candidate = snapshot();
            candidate.remove(key);
            persistAndPublish(candidate);
            return true;
        } catch (WebException failure) {
            NpcAiLog.LOGGER.error("[结算账本] 无副作用撤销未持久化 {}", opKey(operation, settleId), failure);
            return false;
        }
    }

    public static synchronized boolean markNeedsReconciliation(String operation, String settleId, String reason) {
        try {
            // A diagnostic marker may be attempted after a failed commit; it cannot authorize replay.
            ensureLoaded();
            String key = opKey(operation, settleId);
            Entry current = ENTRIES.get(key);
            if (current == null || Status.COMMITTED.name().equals(current.status)) return false;
            Map<String, Entry> candidate = snapshot();
            Entry entry = candidate.get(key);
            entry.status = Status.NEEDS_RECONCILIATION.name();
            entry.updatedAt = System.currentTimeMillis();
            entry.note = reason == null ? "" : reason;
            persistAndPublish(candidate);
            NpcAiLog.LOGGER.error("[结算账本] 待核对 {} phase={} parameters={} reason={}",
                key, entry.phase, entry.parameters, entry.note);
            return true;
        } catch (WebException failure) {
            // Do not claim this marker was durable. Keep the last persisted IN_PROGRESS and lock writes.
            Entry entry = ENTRIES.get(opKey(operation, settleId));
            NpcAiLog.LOGGER.error("[结算账本] 核对标记未落盘；原意图保留 key={} phase={} parameters={} reason={}",
                opKey(operation, settleId), entry == null ? "unknown" : entry.phase,
                entry == null ? "unknown" : entry.parameters, reason, failure);
            return false;
        }
    }

    /** Defensive copy: callers cannot mutate the published state without a durable candidate write. */
    public static synchronized Entry getEntry(String operation, String settleId) {
        try {
            ensureLoaded();
            Entry entry = ENTRIES.get(opKey(operation, settleId));
            return entry == null ? null : copy(entry);
        } catch (WebException failure) {
            throw new IllegalStateException("结算账本不可读取", failure);
        }
    }

    private static synchronized void checkpoint(String operation, String settleId, String phase,
            boolean mutationAttempted) throws WebException {
        ensureWritable();
        String key = opKey(operation, settleId);
        Entry current = ENTRIES.get(key);
        if (current == null || !Status.IN_PROGRESS.name().equals(current.status)) {
            throw new WebException("E_CONFLICT", "结算阶段不可变更");
        }
        Map<String, Entry> candidate = snapshot();
        Entry entry = candidate.get(key);
        entry.phase = phase;
        entry.progress = (entry.progress == null ? "" : entry.progress + "\n") + phase;
        entry.mutationAttempted |= mutationAttempted;
        entry.updatedAt = System.currentTimeMillis();
        persistAndPublish(candidate);
    }

    @FunctionalInterface
    public interface Action<T> { T run() throws Exception; }

    /** Shared production guard, also used by fault-injection tests without a live game/backend. */
    public static final class Transaction {
        private final String operation;
        private final String settleId;
        private final String parameters;
        private final boolean duplicate;
        private final long ownerGeneration;
        private final Path ownerFile;
        private String phase = "preflight";
        private boolean mutationAttempted;
        private boolean commitAttempted;
        private boolean committed;

        private Transaction(String operation, String settleId, String parameters, boolean duplicate) {
            this.operation = operation;
            this.settleId = settleId;
            this.parameters = parameters;
            this.duplicate = duplicate;
            this.ownerGeneration = generation;
            this.ownerFile = file();
        }

        private boolean ownsWorld() {
            return ownerGeneration == generation && ownerFile.equals(file());
        }

        private void requireWorld() throws WebException {
            if (!ownsWorld()) throw new WebException("E_CONFLICT", "结算所属世界已结束，拒绝旧事务回调");
            if (committed || duplicate) throw new WebException("E_CONFLICT", "结算已提交，拒绝再次执行副作用");
        }

        public boolean duplicate() { return duplicate; }

        public void checkpoint(String phase) throws WebException {
            requireWorld();
            SettlementLedger.checkpoint(operation, settleId, phase, mutationAttempted);
            this.phase = phase;
        }

        public <T> T mutate(String stage, Action<T> action) throws Exception {
            requireWorld();
            // Persist an intent before invoking the API, including APIs that return false/null or throw.
            // Local intent is conservative even when the following checkpoint cannot be persisted.
            // No asset API runs unless the durable intent succeeds.
            mutationAttempted = true;
            phase = "attempt:" + stage;
            SettlementLedger.checkpoint(operation, settleId, phase, true);
            T result = action.run();
            checkpoint("returned:" + stage);
            return result;
        }

        public void commit(String note) throws WebException {
            requireWorld();
            commitAttempted = true;
            phase = "commit_after:" + phase;
            SettlementLedger.commit(operation, settleId, note);
            committed = true;
        }

        public <T> T execute(Action<T> action) throws WebException {
            requireWorld();
            if (duplicate) throw new WebException("E_CONFLICT", "重复结算不能再次执行");
            try {
                T result = action.run();
                if (!committed) throw new IllegalStateException("settlement returned without commit");
                return result;
            } catch (Throwable failure) {
                if (!ownsWorld()) {
                    NpcAiLog.LOGGER.error("[结算账本] 旧世界事务停止，原持久意图保留 file={} key={} phase={} parameters={}",
                        ownerFile, opKey(operation, settleId), phase, parameters, failure);
                    throw new WebException("E_RECONCILIATION", "结算所属世界已结束，原意图保留待核对");
                }
                if (committed) {
                    NpcAiLog.LOGGER.error("[结算账本] 提交后处理失败 {}", opKey(operation, settleId), failure);
                    throw new WebException("E_INTERNAL", "结算已提交，后续处理失败；请使用相同 settleId 查询");
                }
                if (!mutationAttempted && !commitAttempted) {
                    if (!abortCleanly(operation, settleId)) {
                        throw new WebException("E_INTERNAL", "结算预检未变更资产，但撤销未落盘，需核对账本");
                    }
                    if (failure instanceof WebException web) throw web;
                    NpcAiLog.LOGGER.error("[结算账本] 预检异常 {} parameters={}", opKey(operation, settleId), parameters, failure);
                    throw new WebException("E_INTERNAL", "结算预检失败，未变更资产");
                }
                String detail = "phase=" + phase + "; failure="
                    + (failure instanceof WebException web ? web.code : failure.getClass().getName())
                    + "; message=" + failure.getMessage();
                markNeedsReconciliation(operation, settleId, detail);
                NpcAiLog.LOGGER.error("[结算账本] 副作用结果待核对 {} parameters={} {}",
                    opKey(operation, settleId), parameters, detail, failure);
                throw new WebException("E_RECONCILIATION", "资产结算结果不确定，需人工核对；勿更换 settleId 重试");
            }
        }

        /** Cache invalidation, order history and player notices cannot undo an already committed trade. */
        public void afterCommit(String stage, Runnable action) {
            if (!committed) throw new IllegalStateException("post-commit action before commit");
            if (!ownsWorld()) return;
            try {
                action.run();
            } catch (Throwable failure) {
                NpcAiLog.LOGGER.error("[结算账本] 已提交，附属操作失败 key={} stage={} parameters={}",
                    opKey(operation, settleId), stage, parameters, failure);
            }
        }
    }

    /** Cumulative repair requests with a different sold checkpoint must not bypass an unresolved one. */
    public static synchronized void requireNoPending(String operation, String parameterPrefix) throws WebException {
        ensureWritable();
        for (Entry entry : ENTRIES.values()) {
            if (operation.equals(entry.operation) && !Status.COMMITTED.name().equals(entry.status)
                    && (entry.parameters == null || entry.parameters.isEmpty()
                        || entry.parameters.startsWith(parameterPrefix))) {
                throw new WebException("E_RECONCILIATION", "该资产已有未决修复，需先核对原结算，不得更换累计值重试");
            }
        }
    }

    public static synchronized Transaction start(String operation, String settleId, String canonicalParameters) throws WebException {
        BeginOutcome outcome = begin(operation, settleId, sha256(canonicalParameters), canonicalParameters);
        return new Transaction(operation, settleId, canonicalParameters, outcome == BeginOutcome.DUPLICATE);
    }

    public static String sha256(String canonicalPayload) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(
                (canonicalPayload == null ? "" : canonicalPayload).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is required for settlement keys", failure);
        }
    }

    private static void ensureWritable() throws WebException {
        ensureLoaded();
        if (writeFailure != null) throw unavailable(writeFailure);
    }

    private static void ensureLoaded() throws WebException {
        if (loadFailure != null) throw unavailable(loadFailure);
        if (loaded) return;
        Path path = file();
        Map<String, Entry> candidate = new LinkedHashMap<>();
        boolean recovered = false;
        try {
            // Only a proven missing directory entry is an empty ledger; access errors and
            // dangling links must not erase durable deduplication credentials.
            boolean absent = false;
            try {
                Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes.class,
                    java.nio.file.LinkOption.NOFOLLOW_LINKS);
            } catch (java.nio.file.NoSuchFileException missing) {
                absent = true;
            }
            if (!absent) {
                JsonObject root = JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8)).getAsJsonObject();
                if (!root.has("version") || !root.get("version").isJsonPrimitive()
                        || !root.getAsJsonPrimitive("version").isNumber()) {
                    throw new IllegalArgumentException("missing ledger version");
                }
                int version = root.get("version").getAsBigDecimal().intValueExact();
                if ((version != 1 && version != 2) || !root.has("entries") || !root.get("entries").isJsonArray()) {
                    throw new IllegalArgumentException("unsupported ledger schema");
                }
                for (JsonElement element : root.getAsJsonArray("entries")) {
                    JsonObject object = element.getAsJsonObject();
                    for (String field : new String[]{"key", "operation", "settleId", "digest", "status"}) {
                        if (!object.has(field) || !object.get(field).isJsonPrimitive()
                                || !object.getAsJsonPrimitive(field).isString()) {
                            throw new IllegalArgumentException("invalid entry field: " + field);
                        }
                    }
                    for (String field : new String[]{"createdAt", "updatedAt"}) {
                        if (!object.has(field) || !object.get(field).isJsonPrimitive()
                                || !object.getAsJsonPrimitive(field).isNumber()) {
                            throw new IllegalArgumentException("invalid entry timestamp: " + field);
                        }
                        object.get(field).getAsBigDecimal().longValueExact();
                    }
                    for (String field : new String[]{"note", "parameters", "phase", "progress"}) {
                        if (object.has(field) && !object.get(field).isJsonNull()
                                && (!object.get(field).isJsonPrimitive() || !object.getAsJsonPrimitive(field).isString())) {
                            throw new IllegalArgumentException("invalid entry text: " + field);
                        }
                    }
                    if (version == 2 && (!object.has("parameters") || object.get("parameters").isJsonNull()
                            || !object.has("phase") || object.get("phase").isJsonNull()
                            || !object.has("mutationAttempted") || !object.get("mutationAttempted").isJsonPrimitive()
                            || !object.getAsJsonPrimitive("mutationAttempted").isBoolean())) {
                        throw new IllegalArgumentException("incomplete write-ahead entry");
                    }
                    Entry entry = GSON.fromJson(object, Entry.class);
                    requireSettleId(entry.settleId);
                    if (!entry.operation.matches("[a-z]+\\.[a-z]+") || !opKey(entry.operation, entry.settleId).equals(entry.key)
                            || !entry.digest.matches("[0-9a-f]{64}") || entry.createdAt <= 0 || entry.updatedAt < entry.createdAt
                            || candidate.containsKey(entry.key)) {
                        throw new IllegalArgumentException("invalid or duplicated ledger entry");
                    }
                    Status.valueOf(entry.status); // Unknown status must not be skipped or treated as committed.
                    entry.parameters = entry.parameters == null ? "" : entry.parameters;
                    if (!entry.parameters.isEmpty() && !sha256(entry.parameters).equals(entry.digest)) {
                        throw new IllegalArgumentException("parameter digest mismatch in ledger");
                    }
                    entry.phase = entry.phase == null ? "legacy" : entry.phase;
                    entry.note = entry.note == null ? "" : entry.note;
                    if (Status.IN_PROGRESS.name().equals(entry.status)) {
                        entry.status = Status.NEEDS_RECONCILIATION.name();
                        entry.updatedAt = Math.max(entry.createdAt, System.currentTimeMillis());
                        entry.note += "; interrupted_before_commit; phase=" + entry.phase;
                        recovered = true;
                    }
                    candidate.put(entry.key, entry);
                }
            }
            if (recovered) persistAndPublish(candidate);
            else publish(candidate);
            loaded = true;
        } catch (Exception failure) {
            loadFailure = "加载或恢复失败: " + failure.getClass().getSimpleName();
            NpcAiLog.LOGGER.error("[结算账本] 禁止资产结算，保留原文件 {}", path, failure);
            throw unavailable(loadFailure);
        }
    }

    private static WebException unavailable(String reason) {
        return new WebException("E_INTERNAL", "结算账本不可用，已停止资产结算，需核对原文件（" + reason + "）");
    }

    private static Entry copy(Entry entry) {
        Entry result = new Entry();
        result.key = entry.key;
        result.operation = entry.operation;
        result.settleId = entry.settleId;
        result.digest = entry.digest;
        result.status = entry.status;
        result.createdAt = entry.createdAt;
        result.updatedAt = entry.updatedAt;
        result.note = entry.note;
        result.parameters = entry.parameters;
        result.phase = entry.phase;
        result.mutationAttempted = entry.mutationAttempted;
        result.progress = entry.progress;
        return result;
    }

    private static Map<String, Entry> snapshot() {
        Map<String, Entry> candidate = new LinkedHashMap<>();
        ENTRIES.forEach((key, entry) -> candidate.put(key, copy(entry)));
        return candidate;
    }

    private static void publish(Map<String, Entry> candidate) {
        ENTRIES.clear();
        ENTRIES.putAll(candidate);
    }

    private static void persistAndPublish(Map<String, Entry> candidate) throws WebException {
        try {
            JsonObject root = new JsonObject();
            root.addProperty("version", 2);
            root.add("entries", GSON.toJsonTree(candidate.values()));
            AtomicFiles.writeString(file(), GSON.toJson(root));
        } catch (Exception failure) {
            writeFailure = "落盘失败: " + failure.getClass().getSimpleName();
            NpcAiLog.LOGGER.error("[结算账本] 候选状态未发布，已停止后续写入", failure);
            throw unavailable(writeFailure);
        }
        publish(candidate);
    }
}
