package com.kghua.npcai.mailbridge;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kghua.npcai.data.AtomicFiles;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/** Durable delivery intents. No mailbox or K-coin side effect precedes a successful write.
 * Completed receipts are never evicted. An expired uncertain attempt must be reconciled, not replayed:
 * Lottery 1.1.66 can prune the mailbox's sendOnce deduplication record after expiry.
 */
public final class MailDeliveryStore {
    public enum State { WAITING_RESPONSE, PENDING, MAIL_CONFIRMED, COMPLETE, NEEDS_RECONCILIATION }

    public record Payload(String operationId, UUID recipient, String gameId, String sender,
                          String title, String content, long notBefore, long expiresAt,
                          int[] cards, int lottery, int coins, String questionnaireId) {
        public Payload {
            if (operationId == null || operationId.isBlank() || operationId.length() > 512
                    || recipient == null || gameId == null || gameId.isBlank()
                    || sender == null || title == null || content == null || cards == null
                    || cards.length != 4 || coins < 0 || coins > 100000 || lottery < 0
                    || notBefore < 0 || expiresAt < 0 || questionnaireId == null) {
                throw new IllegalArgumentException("Invalid mail intent");
            }
            cards = cards.clone();
            MailBridge.validateAttachments(cards);
            for (int count : cards) if (count < 0) throw new IllegalArgumentException("Negative card count");
            if (!questionnaireId.isEmpty()) UUID.fromString(questionnaireId);
        }
        @Override public int[] cards() { return cards.clone(); }
        public String key() { return keyFor(operationId, recipient); }
        public String digest() { return sha256(new Gson().toJson(this)); }
    }

    public record Intent(Payload payload, String digest, State state, boolean attempted, String reason) {}
    @FunctionalInterface public interface Writer { void write(Path path, String json) throws IOException; }
    @FunctionalInterface public interface Sender { boolean send(Payload payload, String key) throws Exception; }
    @FunctionalInterface public interface RewardSink { boolean enqueue(String gameId, String mailId, int coins); }

    private static final Gson GSON = new Gson();
    private final Path file;
    private final Writer writer;
    private final LongSupplier clock;
    private Map<String, Intent> intents = new LinkedHashMap<>();
    private boolean loaded;
    private int retryCursor;
    private IOException loadFailure;

    public MailDeliveryStore(Path file) { this(file, AtomicFiles::writeString, System::currentTimeMillis); }
    public MailDeliveryStore(Path file, Writer writer, LongSupplier clock) {
        this.file = file;
        this.writer = writer;
        this.clock = clock;
    }

    public static String parametersDigest(String text) { return sha256(text); }

    public static String keyFor(String operationId, UUID recipient) {
        if (operationId == null || operationId.isBlank() || recipient == null)
            throw new IllegalArgumentException("Stable operation ID and recipient required");
        return "western_cowboy:mail:v1:" + sha256(operationId.length() + ":" + operationId + ":" + recipient);
    }

    public synchronized Intent find(String operationId, UUID recipient) throws IOException {
        load();
        return intents.get(keyFor(operationId, recipient));
    }

    public synchronized List<Intent> snapshot() throws IOException {
        load();
        return List.copyOf(intents.values());
    }

    /** A reused operation/recipient with different parameters is a hard conflict. */
    public synchronized Intent prepare(Payload payload) throws IOException {
        load();
        Intent old = intents.get(payload.key());
        if (old != null) {
            if (!old.digest().equals(payload.digest())) throw new IOException("Mail intent parameter conflict: " + payload.key());
            return old;
        }
        Intent next = new Intent(payload, payload.digest(), payload.questionnaireId().isEmpty()
            ? State.PENDING : State.WAITING_RESPONSE, false, "");
        persist(next);
        return next;
    }

    /** Legacy unmarked deliveries have no authoritative result; preserve evidence without sending. */
    public synchronized void reconcile(Payload payload, String reason) throws IOException {
        load();
        Intent old = intents.get(payload.key());
        if (old != null) {
            if (!old.digest().equals(payload.digest())) throw new IOException("Mail reconciliation parameter conflict");
            return;
        }
        persist(new Intent(payload, payload.digest(), State.NEEDS_RECONCILIATION, true, reason));
    }

    public synchronized boolean process(String operationId, UUID recipient, Predicate<Payload> gate,
                                        Sender sender, RewardSink rewards) throws IOException {
        load();
        Intent entry = intents.get(keyFor(operationId, recipient));
        if (entry == null) return false;
        if (entry.state() == State.COMPLETE) return true;
        if (entry.state() == State.NEEDS_RECONCILIATION) return false;
        Payload payload = entry.payload();
        if (entry.state() == State.WAITING_RESPONSE) {
            if (!gate.test(payload)) return false;
            entry = new Intent(payload, entry.digest(), State.PENDING, false, "Answer commit confirmed");
            persist(entry); // Reward becomes independent of questionnaire deletion/unbinding only after this gate.
        }
        if (entry.state() == State.PENDING) {
            long now = clock.getAsLong();
            if (now < payload.notBefore()) return false;
            if (payload.expiresAt() > 0 && now >= payload.expiresAt()) {
                persist(new Intent(payload, entry.digest(), State.NEEDS_RECONCILIATION, entry.attempted(),
                    "Expired before durable mailbox confirmation; do not replay sendOnce"));
                return false;
            }
            if (!entry.attempted()) {
                entry = new Intent(payload, entry.digest(), State.PENDING, true, "Mailbox attempt prepared");
                persist(entry);
            }
            final boolean sent;
            try {
                sent = sender.send(payload, payload.key());
            } catch (Exception | LinkageError failure) {
                // Attempt is already durable; a later in-window sendOnce safely resolves an uncertain result.
                persist(new Intent(payload, entry.digest(), State.PENDING, true,
                    "Pinned mailbox sendOnce unavailable/uncertain: " + failure.getClass().getSimpleName()));
                return false;
            }
            if (!sent) return false;
            entry = new Intent(payload, entry.digest(), State.MAIL_CONFIRMED, true, "Mailbox confirmed");
            persist(entry);
        }
        // This event is derived from the same persisted payload even if the bridge is unavailable.
        // A crash after enqueue can re-enqueue the SAME event; website business deduplication is required.
        if (payload.coins() > 0 && !rewards.enqueue(payload.gameId(), payload.key(), payload.coins())) return false;
        persist(new Intent(payload, entry.digest(), State.COMPLETE, true, "Mailbox confirmed; reward event durably queued"));
        return true;
    }

    public synchronized void retry(Predicate<Payload> gate, Sender sender, RewardSink rewards, int limit) throws IOException {
        load();
        List<Intent> pending = intents.values().stream()
            .filter(intent -> intent.state() == State.WAITING_RESPONSE || intent.state() == State.PENDING
                || intent.state() == State.MAIL_CONFIRMED).toList();
        if (pending.isEmpty() || limit <= 0) return;
        int start = Math.floorMod(retryCursor, pending.size());
        int count = Math.min(limit, pending.size());
        retryCursor = (start + count) % pending.size();
        for (int i = 0; i < count; i++) {
            Intent intent = pending.get((start + i) % pending.size());
            process(intent.payload().operationId(), intent.payload().recipient(), gate, sender, rewards);
        }
    }

    private void persist(Intent next) throws IOException {
        Map<String, Intent> candidate = new LinkedHashMap<>(intents);
        candidate.put(next.payload().key(), next);
        JsonObject root = new JsonObject();
        root.addProperty("version", 1);
        JsonArray array = new JsonArray();
        for (Intent entry : candidate.values()) array.add(GSON.toJsonTree(entry));
        root.add("intents", array);
        try {
            writer.write(file, root.toString());
            intents = candidate; // Never publish an in-memory success before persistence succeeds.
        } catch (IOException | RuntimeException failure) {
            // Replacement may have succeeded before cleanup reported failure. The next operation
            // must reload the actual receipt rather than overwrite it with this stale snapshot.
            loaded = false;
            throw failure;
        }
    }

    private void load() throws IOException {
        if (loadFailure != null) throw new IOException("Mail intent store unavailable", loadFailure);
        if (loaded) return;
        try {
            Map<String, Intent> candidate = new LinkedHashMap<>();
            if (!Files.notExists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                JsonObject root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
                if (!root.has("version") || !root.get("version").isJsonPrimitive()
                        || !root.getAsJsonPrimitive("version").isNumber()
                        || root.get("version").getAsBigDecimal().intValueExact() != 1
                        || !root.has("intents") || !root.get("intents").isJsonArray())
                    throw new IOException("Unsupported mail intent store");
                for (var json : root.getAsJsonArray("intents")) {
                    JsonObject receipt = json.getAsJsonObject();
                    if (!receipt.has("attempted") || !receipt.get("attempted").isJsonPrimitive()
                            || !receipt.getAsJsonPrimitive("attempted").isBoolean())
                        throw new IOException("Missing mail attempt receipt");
                    Intent entry = GSON.fromJson(json, Intent.class);
                    if (entry == null || entry.payload() == null || entry.state() == null || entry.reason() == null
                            || !entry.payload().digest().equals(entry.digest())
                            || (entry.state() == State.COMPLETE || entry.state() == State.MAIL_CONFIRMED) && !entry.attempted()
                            || candidate.putIfAbsent(entry.payload().key(), entry) != null)
                        throw new IOException("Invalid or conflicting mail intent receipt");
                }
            }
            intents = candidate;
            loaded = true;
        } catch (Exception failure) {
            loadFailure = failure instanceof IOException io ? io : new IOException("Corrupt mail intent store", failure);
            throw loadFailure; // Do not turn corrupt data into an empty writable store.
        }
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
