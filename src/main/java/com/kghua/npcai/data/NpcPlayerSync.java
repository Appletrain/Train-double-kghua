package com.kghua.npcai.data;

import com.cowboymod.knife.YiyiBladeActionStore;
import com.google.gson.*;
import com.habitrain.core.api.PlayerSyncProvider;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Extract a player's fields from shared files. Never import server settings or other players. */
public abstract class NpcPlayerSync implements PlayerSyncProvider {
    public static final PlayerSyncProvider TITLES = new Titles();
    public static final PlayerSyncProvider HIDDEN = new Hidden();
    public static final PlayerSyncProvider BLADE = new Blade();
    public static final PlayerSyncProvider PENALTIES = new Penalties();
    private Path cachedWorld;
    private final String file;
    private long stamp = -1;
    private Map<UUID, JsonObject> cache = Map.of();
    NpcPlayerSync(String file) { this.file = file; }
    public String id() { return "npc_" + file; }
    abstract void split(JsonObject root, Map<UUID, JsonObject> out);
    abstract void apply(UUID id, JsonObject data) throws IOException;
    private synchronized void load(Path world) throws IOException {
        Path path = world.resolve("npctalltome").resolve(file + ".json");
        if (Files.isSymbolicLink(path) || Files.isSymbolicLink(path.getParent())) throw new IOException("Linked data");
        long time = Files.notExists(path) ? 0 : Files.getLastModifiedTime(path).toMillis();
        if (stamp == time && world.equals(cachedWorld)) return;
        Map<UUID, JsonObject> next = new HashMap<>();
        if (time > 0) {
            if (Files.size(path) > 16777216) throw new IOException("Oversize NPC file");
            split(JsonParser.parseString(Files.readString(path)).getAsJsonObject(), next);
        }
        cache = next;
        cachedWorld = world;
        stamp = time;
    }
    public synchronized Map<UUID, Long> discover(Path world) throws IOException {
        load(world);
        Map<UUID, Long> found = new HashMap<>();
        cache.keySet().forEach(id -> found.put(id, stamp));
        return found;
    }
    public synchronized Snapshot read(Path world, UUID id) throws IOException {
        load(world);
        var data = cache.get(id);
        return data == null ? null : new Snapshot(stamp, data.toString());
    }
    public synchronized Snapshot reset(Path world, UUID id) throws IOException {
        load(world);
        if (stamp <= 0 || cache.containsKey(id) || this instanceof Hidden) return null;
        return new Snapshot(stamp, "{}");
    }
    public synchronized void write(Path world, UUID id, String json) throws IOException {
        if (!world.resolve("npctalltome").equals(NpcAiPaths.root())) throw new IOException("Unbound NPC store");
        apply(id, JsonParser.parseString(json).getAsJsonObject());
        stamp = -1;
    }
    public static final class Titles extends NpcPlayerSync {
        public Titles() { super("player_titles"); }
        void split(JsonObject root, Map<UUID, JsonObject> out) {
            root.entrySet().forEach(e -> {
                JsonObject title = e.getValue().getAsJsonObject();
                title.remove("appliedTeamName");
                out.put(UUID.fromString(e.getKey()), title);
            });
        }
        void apply(UUID id, JsonObject data) throws IOException {
            TitleStorage.syncTitle(id, data.size() == 0 ? null : new Gson().fromJson(data, TitleStorage.TitleSetting.class));
        }
    }
    public static final class Hidden extends NpcPlayerSync {
        public Hidden() { super("hidden_questionnaires"); }
        void split(JsonObject root, Map<UUID, JsonObject> out) {
            root.entrySet().forEach(e -> {
                JsonObject hidden = new JsonObject();
                var ids = new TreeSet<String>();
                e.getValue().getAsJsonArray().forEach(el -> ids.add(el.getAsString()));
                hidden.add("hidden", new Gson().toJsonTree(ids));
                out.put(UUID.fromString(e.getKey()), hidden);
            });
        }
        void apply(UUID id, JsonObject data) throws IOException {
            Set<String> hidden = new HashSet<>();
            data.getAsJsonArray("hidden").forEach(el -> hidden.add(UUID.fromString(el.getAsString()).toString()));
            PlayerHiddenQuestionnaireStorage.syncHidden(id, hidden);
        }
    }
    public static final class Blade extends NpcPlayerSync {
        public Blade() { super("yiyi_blade_action"); }
        void split(JsonObject root, Map<UUID, JsonObject> out) {
            for (var el : root.getAsJsonArray("disabled")) {
                JsonObject disabled = new JsonObject();
                disabled.addProperty("enabled", false);
                out.put(UUID.fromString(el.getAsString()), disabled);
            }
        }
        void apply(UUID id, JsonObject data) throws IOException {
            YiyiBladeActionStore.syncEnabled(id, data.size() == 0 || data.get("enabled").getAsBoolean());
        }
    }
    public static final class Penalties extends NpcPlayerSync {
        static final List<String> FIELDS = List.of("counts", "punishmentCounts", "pendingPunishments", "currentRequired", "cleanRounds");
        public Penalties() { super("cerebellum"); }
        void split(JsonObject root, Map<UUID, JsonObject> out) {
            for (String field : FIELDS) {
                if (!root.has(field)) continue;
                root.getAsJsonObject(field).entrySet().forEach(e -> out.computeIfAbsent(UUID.fromString(e.getKey()),
                        key -> new JsonObject()).addProperty(field, e.getValue().getAsInt()));
            }
        }
        void apply(UUID id, JsonObject data) throws IOException { CerebellumStorage.syncPlayer(id, data); }
    }
}
