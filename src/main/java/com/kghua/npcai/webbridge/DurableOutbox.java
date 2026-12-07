package com.kghua.npcai.webbridge;

import com.google.gson.*;
import com.kghua.npcai.data.AtomicFiles;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.NoSuchFileException;
import java.util.*;
import java.util.function.Function;

/** Business-ACK outbox. No transport callback may remove an item. */
public final class DurableOutbox {
    @FunctionalInterface public interface Writer { void write(Path path, String text) throws IOException; }
    @FunctionalInterface public interface Transport {
        boolean send(JsonObject item, Runnable onSent, java.util.function.Consumer<Throwable> onFailure);
    }
    private final Path path;
    private final Function<JsonObject, String> keyOf;
    private final Writer writer;
    private final Map<String, JsonObject> pending = new LinkedHashMap<>();
    private final Map<String, JsonObject> completed = new LinkedHashMap<>();
    private final Map<String, Long> retryAt = new HashMap<>();
    private final Map<String, Integer> attempts = new HashMap<>();
    private boolean loaded;
    private IOException loadFailure;

    public DurableOutbox(Path path, Function<JsonObject, String> keyOf) {
        this(path, keyOf, AtomicFiles::writeString);
    }

    public DurableOutbox(Path path, Function<JsonObject, String> keyOf, Writer writer) {
        this.path = path;
        this.keyOf = keyOf;
        this.writer = writer;
    }

    private void load() throws IOException {
        if (loadFailure != null) throw new IOException("Outbox is blocked; preserve file for reconciliation", loadFailure);
        if (loaded) return;
        try {
            Map<String, JsonObject> p = new LinkedHashMap<>(), c = new LinkedHashMap<>();
            String text = null;
            try {
                text = Files.readString(path, StandardCharsets.UTF_8);
            } catch (NoSuchFileException e) {
                // exists() also returns false on inaccessible paths; only proven absence is empty.
                if (!Files.notExists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) throw e;
            }
            if (text != null) {
                JsonObject root = JsonParser.parseString(text).getAsJsonObject();
                boolean versioned = root.has("format");
                if (versioned && (!root.get("format").isJsonPrimitive()
                        || !root.getAsJsonPrimitive("format").isNumber()
                        || root.get("format").getAsBigDecimal().intValueExact() != 2))
                    throw new IOException("Unsupported outbox format");
                if (!versioned && root.has("completed")) throw new IOException("Missing outbox format");
                read(root.getAsJsonArray("items"), p, true);
                // Missing tombstones in a v2 file is corruption, not a legacy empty history.
                read(root.getAsJsonArray("completed"), c, versioned);
                for (String key : p.keySet()) if (c.containsKey(key)) throw new IOException("Contradictory outbox key");
            }
            pending.clear();
            completed.clear();
            retryAt.clear();
            attempts.clear();
            pending.putAll(p);
            completed.putAll(c);
            loaded = true;
        } catch (Exception e) {
            loadFailure = new IOException("Cannot load outbox " + path.getFileName(), e);
            throw loadFailure;
        }
    }

    private void read(JsonArray array, Map<String, JsonObject> target, boolean required) throws IOException {
        if (array == null) {
            if (required) throw new IOException("Missing outbox items");
            return;
        }
        for (JsonElement el : array) {
            JsonObject item = el.getAsJsonObject();
            String key = keyOf.apply(item);
            if (key == null || key.isBlank() || target.putIfAbsent(key, item.deepCopy()) != null)
                throw new IOException("Invalid or duplicate outbox key");
        }
    }

    public synchronized boolean enqueue(JsonObject item) throws IOException {
        load();
        String key;
        try {
            key = keyOf.apply(item);
        } catch (RuntimeException e) {
            throw new IOException("Invalid outbox item", e);
        }
        if (key == null || key.isBlank()) throw new IOException("Invalid outbox item");
        JsonObject old = pending.containsKey(key) ? pending.get(key) : completed.get(key);
        if (old != null) {
            if (!old.equals(item)) throw new IOException("Outbox key reused with conflicting parameters");
            return false;
        }
        Map<String, JsonObject> next = new LinkedHashMap<>(pending);
        next.put(key, item.deepCopy());
        persist(next, completed);
        pending.put(key, item.deepCopy());
        return true;
    }

    public synchronized boolean acknowledge(String key) throws IOException {
        load();
        JsonObject item = pending.get(key);
        if (item == null) return false;
        Map<String, JsonObject> next = new LinkedHashMap<>(pending);
        Map<String, JsonObject> done = new LinkedHashMap<>(completed);
        next.remove(key);
        done.put(key, item);
        persist(next, done);
        pending.remove(key);
        completed.put(key, item);
        retryAt.remove(key);
        attempts.remove(key);
        return true;
    }

    /** Bounded work per tick; deadlines use monotonic time, ACK loss retries without reconnect. */
    public synchronized List<JsonObject> due(long nowMs, int limit) throws IOException {
        load();
        List<JsonObject> result = new ArrayList<>();
        List<String> selected = new ArrayList<>();
        for (var entry : pending.entrySet()) {
            if (result.size() >= limit) break;
            String key = entry.getKey();
            Long deadline = retryAt.get(key);
            if (deadline != null && nowMs < deadline) continue;
            int attempt = Math.min(attempts.getOrDefault(key, 0) + 1, 6);
            attempts.put(key, attempt);
            retryAt.put(key, nowMs + Math.min(60_000L, 2_000L << (attempt - 1)));
            result.add(entry.getValue().deepCopy());
            selected.add(key);
        }
        // Rotate attempted items behind unsent work, so permanently missing ACKs cannot
        // starve newer events once a large queue reaches the 60-second retry cap.
        for (String key : selected) pending.put(key, pending.remove(key));
        return result;
    }

    /** Production send gate: no ACK capability means no dispatch, and transport completion
     * has no reference to acknowledge(). Only the separate business-ACK handler can remove. */
    public int dispatchDue(boolean ready, boolean ackSupported, long nowMs, int limit,
                           Transport sender, java.util.function.Consumer<Throwable> onFailure) throws IOException {
        if (!ready || !ackSupported) return 0;
        List<JsonObject> batch = due(nowMs, limit);
        for (JsonObject item : batch) {
            if (!sender.send(item, () -> { }, onFailure))
                onFailure.accept(new IOException("Transport not ready; pending event retained"));
        }
        return batch.size();
    }

    public synchronized int pendingCount() throws IOException { load(); return pending.size(); }

    private void persist(Map<String, JsonObject> p, Map<String, JsonObject> c) throws IOException {
        JsonObject root = new JsonObject();
        root.addProperty("format", 2);
        JsonArray items = new JsonArray(), done = new JsonArray();
        p.values().forEach(items::add);
        c.values().forEach(done::add);
        root.add("items", items);
        root.add("completed", done);
        try {
            writer.write(path, new GsonBuilder().setPrettyPrinting().create().toJson(root));
        } catch (IOException | RuntimeException e) {
            // A writer may replace the file and then fail (e.g. cleanup). Re-read its actual
            // state before any subsequent send/mutation rather than overwrite unknown results.
            loaded = false;
            if (e instanceof IOException io) throw io;
            throw new IOException("Outbox write failed", e);
        }
    }
}
