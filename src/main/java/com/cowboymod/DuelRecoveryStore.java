package com.cowboymod;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kghua.npcai.data.AtomicFiles;
import com.kghua.npcai.data.NpcAiPaths;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.agmas.harpymodloader.modifiers.HMLModifiers;
import org.agmas.harpymodloader.modifiers.SREModifier;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Write-ahead recovery journal. Player data and this file are NOT one atomic transaction. */
public final class DuelRecoveryStore {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String FILE_NAME = "duel_recovery.json";
    private static final Map<UUID, RecoveryEntry> ENTRIES = new HashMap<>();
    // Only trusted in this process. A restarted RESTORING operation must inspect a player receipt,
    // never infer that it is safe to overwrite an inventory from journal booleans alone.
    private static final Map<UUID, Progress> LIVE_PROGRESS = new HashMap<>();
    private static boolean loaded;
    private static RuntimeException loadFailure;

    interface JournalIo {
        String read(Path path) throws java.io.IOException;
        void write(Path path, String content) throws java.io.IOException;
    }

    private static final JournalIo FILE_IO = new JournalIo() {
        public String read(Path path) throws java.io.IOException {
            try {
                Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes.class,
                        java.nio.file.LinkOption.NOFOLLOW_LINKS);
            } catch (java.nio.file.NoSuchFileException absent) {
                return null; // Only a proven absent entry is an empty journal; access errors propagate.
            }
            return Files.readString(path, StandardCharsets.UTF_8);
        }
        public void write(Path path, String content) throws java.io.IOException {
            AtomicFiles.writeString(path, content);
        }
    };
    private static JournalIo journalIo = FILE_IO;

    static synchronized void setTestIo(JournalIo io) {
        if (!NpcAiPaths.isTestRootSet()) throw new IllegalStateException("Journal fault injection requires test root");
        journalIo = io == null ? FILE_IO : io;
        resetCache();
    }

    static {
        NpcAiPaths.registerResetHook(DuelRecoveryStore::resetCache);
    }

    private DuelRecoveryStore() {}

    public enum Phase { PREPARED, ACTIVE, RESTORING, RESTORED, NEEDS_RECONCILIATION }
    public enum Receipt { ACTIVE, RESTORED, UNKNOWN }
    public enum RecoveryResult { COMPLETE, WAITING_FOR_GAMEPLAY, NEEDS_RECONCILIATION }

    static final class ReconciliationRequired extends IllegalStateException {
        ReconciliationRequired(String reason) { super(reason); }
    }

    public static final class RecoveryEntry {
        public final UUID playerUuid;
        public final String dimensionId;
        public final double x, y, z;
        public final float yaw, pitch;
        public final List<String> itemSnbt;
        public final List<String> modifierIds;
        public boolean pendingVoodooDeath;
        public boolean matchEnded;
        /** "desert" = 离开决斗场；其它/缺省 = 正常决斗失败。 */
        public String voodooReason = "loss";
        public String duelId;
        public String matchId;
        public Phase phase = Phase.NEEDS_RECONCILIATION;
        public String problem = "legacy journal has no durable player receipt";

        public RecoveryEntry(UUID playerUuid, String dimensionId, double x, double y, double z,
                             float yaw, float pitch, List<String> itemSnbt, List<String> modifierIds,
                             boolean pendingVoodooDeath, boolean matchEnded) {
            this.playerUuid = playerUuid;
            this.dimensionId = dimensionId;
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
            this.itemSnbt = new ArrayList<>(java.util.Objects.requireNonNull(itemSnbt));
            this.modifierIds = new ArrayList<>(java.util.Objects.requireNonNull(modifierIds));
            this.pendingVoodooDeath = pendingVoodooDeath;
            this.matchEnded = matchEnded;
        }

        public ResourceKey<Level> dimensionKey() {
            ResourceLocation rl = ResourceLocation.tryParse(dimensionId);
            if (rl == null) throw new IllegalStateException("Invalid recovery dimension: " + dimensionId);
            return ResourceKey.create(Registries.DIMENSION, rl);
        }

        public Vec3 position() { return new Vec3(x, y, z); }

        private RecoveryEntry copy() {
            RecoveryEntry e = new RecoveryEntry(playerUuid, dimensionId, x, y, z, yaw, pitch,
                    itemSnbt, modifierIds, pendingVoodooDeath, matchEnded);
            e.duelId = duelId;
            e.matchId = matchId;
            e.voodooReason = voodooReason;
            e.phase = phase;
            e.problem = problem;
            return e;
        }

        /** 旧日志缺省按正常决斗失败处理；只有明确标记 desert 才显示「违背决斗意志」。 */
        public net.minecraft.resources.ResourceLocation voodooReasonResource() {
            return "desert".equals(voodooReason)
                    ? WesternCowboyComponent.DUEL_DESERT_REASON
                    : WesternCowboyComponent.DUEL_LOSS_REASON;
        }
    }

    /** Production adapter and fault-test boundary: these operations act on an actual participant. */
    interface RecoveryActions {
        /** Completed in-memory steps belong to a player entity, not merely its reusable UUID. */
        default Object participantIdentity() { return this; }
        Receipt receipt(RecoveryEntry entry) throws Exception;
        void validate(RecoveryEntry entry) throws Exception;
        void armAndConfirm(RecoveryEntry entry) throws Exception;
        void restoreInventory(RecoveryEntry entry) throws Exception;
        void restorePosition(RecoveryEntry entry) throws Exception;
        void restoreModifiers(RecoveryEntry entry) throws Exception;
        void saveAndConfirmRestored(RecoveryEntry entry) throws Exception;
        void scheduleGameplay(RecoveryEntry entry) throws Exception;
    }

    private static final class Progress {
        final Object participantIdentity;
        boolean inventory, position, modifiers;
        boolean inventoryAttempted;

        Progress(Object participantIdentity) { this.participantIdentity = participantIdentity; }
    }

    /** Both snapshots and both durable ACTIVE player receipts precede the first destructive effect. */
    static synchronized void preparePair(RecoveryEntry first, RecoveryActions firstActions,
                                         RecoveryEntry second, RecoveryActions secondActions) throws Exception {
        ensureLoaded();
        if (first.playerUuid.equals(second.playerUuid) || ENTRIES.containsKey(first.playerUuid)
                || ENTRIES.containsKey(second.playerUuid)) {
            throw new IllegalStateException("Participant already has pending duel recovery");
        }
        Map<UUID, RecoveryEntry> candidate = new HashMap<>(ENTRIES);
        candidate.put(first.playerUuid, first.copy());
        candidate.put(second.playerUuid, second.copy());
        publish(candidate);
        firstActions.armAndConfirm(first);
        secondActions.armAndConfirm(second);
        candidate = new HashMap<>(ENTRIES);
        RecoveryEntry a = first.copy(), b = second.copy();
        a.phase = b.phase = Phase.ACTIVE;
        candidate.put(a.playerUuid, a);
        candidate.put(b.playerUuid, b);
        publish(candidate);
    }

    /** Shared by online rollback, login and tick retries. No role or active-game requirement for assets. */
    static synchronized RecoveryResult recover(UUID uuid, RecoveryActions actions, boolean sameMatch) throws Exception {
        RecoveryEntry e = get(uuid);
        if (e == null) return RecoveryResult.COMPLETE;
        if (e.phase == Phase.NEEDS_RECONCILIATION) return RecoveryResult.NEEDS_RECONCILIATION;
        if (e.phase == Phase.PREPARED) {
            // No destructive effect is permitted until BOTH receipts were confirmed and ACTIVE committed.
            remove(uuid);
            return RecoveryResult.COMPLETE;
        }
        Progress previous = LIVE_PROGRESS.get(uuid);
        if (previous != null && previous.participantIdentity != actions.participantIdentity()) {
            // Respawn can replace the entity without firing JOIN. Do not carry completed steps
            // onto a new inventory; the durable receipt/reconciliation rules must decide anew.
            LIVE_PROGRESS.remove(uuid);
        }
        Receipt receipt = actions.receipt(e);
        if (receipt == Receipt.RESTORED) {
            // Player file already proves restoration. Never overwrite subsequently acquired items.
            e.phase = Phase.RESTORED;
            put(e);
        } else if (e.phase == Phase.RESTORED || (!LIVE_PROGRESS.containsKey(uuid) && receipt != Receipt.ACTIVE)
                || (e.phase == Phase.RESTORING && !LIVE_PROGRESS.containsKey(uuid))) {
            return reconcile(e, "player/journal commit window is ambiguous; inventory was NOT overwritten");
        }
        if (e.phase != Phase.RESTORED) {
            Progress progress = LIVE_PROGRESS.get(uuid);
            if (progress == null) {
                try {
                    actions.validate(e); // Decode and inspect before clearing; changed inventories never auto-retry.
                } catch (ReconciliationRequired ex) {
                    return reconcile(e, ex.getMessage());
                }
                e.phase = Phase.RESTORING;
                put(e);
                progress = new Progress(actions.participantIdentity());
                LIVE_PROGRESS.put(uuid, progress);
            }
            if (!progress.inventory) {
                if (progress.inventoryAttempted) return reconcile(e, "inventory restore failed part-way");
                progress.inventoryAttempted = true;
                actions.restoreInventory(e);
                progress.inventory = true;
            }
            if (!progress.position) {
                actions.restorePosition(e);
                progress.position = true;
            }
            if (!progress.modifiers) {
                if (sameMatch && !e.matchEnded) actions.restoreModifiers(e);
                progress.modifiers = true;
            }
            actions.saveAndConfirmRestored(e);
            e.phase = Phase.RESTORED;
            put(e);
        }
        LIVE_PROGRESS.remove(uuid);
        if (sameMatch && !e.matchEnded && e.pendingVoodooDeath) {
            actions.scheduleGameplay(e);
            return RecoveryResult.WAITING_FOR_GAMEPLAY;
        }
        remove(uuid); // Only after the PLAYER file was confirmed, not merely after teleport/setItem.
        return RecoveryResult.COMPLETE;
    }

    private static RecoveryResult reconcile(RecoveryEntry e, String problem) {
        e.phase = Phase.NEEDS_RECONCILIATION;
        e.problem = problem;
        put(e);
        LIVE_PROGRESS.remove(e.playerUuid);
        CowboyLog.LOGGER.error("Duel recovery needs reconciliation: player={}, duel={}, reason={}",
                e.playerUuid, e.duelId, problem);
        return RecoveryResult.NEEDS_RECONCILIATION;
    }

    private static synchronized void resetCache() {
        ENTRIES.clear();
        LIVE_PROGRESS.clear();
        loaded = false;
        loadFailure = null;
    }

    private static Path file() { return NpcAiPaths.resolve(FILE_NAME); }

    public static synchronized void loadAndMarkRestarted() {
        resetCache();
        ensureLoaded();
        markAllMatchEnded();
    }

    public static synchronized void put(RecoveryEntry entry) {
        ensureLoaded();
        validateEntry(entry);
        Map<UUID, RecoveryEntry> candidate = new HashMap<>(ENTRIES);
        candidate.put(entry.playerUuid, entry.copy());
        publish(candidate);
    }

    public static synchronized RecoveryEntry get(UUID uuid) {
        ensureLoaded();
        RecoveryEntry e = ENTRIES.get(uuid);
        return e == null ? null : e.copy();
    }

    static synchronized void participantReloaded(UUID uuid) {
        LIVE_PROGRESS.remove(uuid); // A new player entity cannot inherit in-memory restoration steps.
    }

    static synchronized List<UUID> pendingPlayers() {
        ensureLoaded();
        return new ArrayList<>(ENTRIES.keySet());
    }

    public static synchronized void markPendingDeath(UUID uuid) {
        markPendingDeath(uuid, "loss");
    }

    public static synchronized void markPendingDeath(UUID uuid, String reason) {
        RecoveryEntry e = get(uuid);
        if (e != null && !e.matchEnded) {
            e.pendingVoodooDeath = true;
            e.voodooReason = "desert".equals(reason) ? "desert" : "loss";
            put(e);
        }
    }

    public static synchronized void markAllMatchEnded() { markMatchEnded(null); }

    static synchronized void markMatchEnded(String dimensionId) {
        ensureLoaded();
        Map<UUID, RecoveryEntry> candidate = new HashMap<>(ENTRIES);
        for (RecoveryEntry old : ENTRIES.values()) {
            if (dimensionId != null && !dimensionId.equals(old.dimensionId)) continue;
            RecoveryEntry e = old.copy();
            e.matchEnded = true;
            e.pendingVoodooDeath = false;
            candidate.put(e.playerUuid, e);
        }
        if (!candidate.isEmpty()) publish(candidate);
    }

    public static synchronized void remove(UUID uuid) {
        ensureLoaded();
        if (!ENTRIES.containsKey(uuid)) return;
        Map<UUID, RecoveryEntry> candidate = new HashMap<>(ENTRIES);
        candidate.remove(uuid);
        publish(candidate);
        LIVE_PROGRESS.remove(uuid);
    }

    public static List<String> serializeItems(List<ItemStack> stacks, HolderLookup.Provider registries) {
        if (stacks == null) throw new IllegalStateException("Missing duel inventory snapshot");
        List<String> out = new ArrayList<>();
        for (ItemStack stack : stacks) {
            if (stack == null) throw new IllegalStateException("Null duel inventory item");
            if (stack.isEmpty()) { out.add(""); continue; }
            var tag = stack.save(registries, new CompoundTag());
            // save(provider, tag) returns the encoded tag; do not assume the argument was mutated.
            out.add(tag.toString());
        }
        return out;
    }

    public static List<ItemStack> deserializeItems(List<String> snbtList, HolderLookup.Provider registries) {
        if (snbtList == null) throw new IllegalStateException("Missing recovery inventory");
        List<ItemStack> out = new ArrayList<>();
        for (String snbt : snbtList) {
            if (snbt == null) throw new IllegalStateException("Null recovery item");
            if (snbt.isEmpty()) { out.add(ItemStack.EMPTY); continue; }
            try {
                ItemStack stack = ItemStack.parseOptional(registries, TagParser.parseTag(snbt));
                if (stack.isEmpty()) throw new IllegalStateException("Nonempty recovery item decoded as empty");
                out.add(stack);
            } catch (Exception ex) {
                throw new IllegalStateException("Cannot decode recovery item; snapshot retained", ex);
            }
        }
        return out;
    }

    public static List<SREModifier> resolveModifiers(List<String> ids) {
        List<SREModifier> out = new ArrayList<>();
        for (String id : ids) {
            SREModifier found = null;
            for (SREModifier mod : HMLModifiers.MODIFIERS) {
                if (mod.identifier() != null && id.equals(mod.identifier().toString())) { found = mod; break; }
            }
            if (found == null) throw new IllegalStateException("Unknown recovery modifier: " + id);
            out.add(found);
        }
        return out;
    }

    public static String dimensionId(MinecraftServer server, ResourceKey<Level> key) {
        if (key == null) throw new IllegalStateException("Missing recovery dimension");
        return key.location().toString();
    }

    private static void validateEntry(RecoveryEntry e) {
        if (e == null || e.playerUuid == null || e.dimensionId == null || e.dimensionId.isBlank()
                || !Double.isFinite(e.x) || !Double.isFinite(e.y) || !Double.isFinite(e.z)
                || !Float.isFinite(e.yaw) || !Float.isFinite(e.pitch) || e.phase == null
                || e.itemSnbt.contains(null) || e.modifierIds.contains(null)) {
            throw new IllegalStateException("Invalid duel recovery entry");
        }
        if (e.phase != Phase.NEEDS_RECONCILIATION && (e.duelId == null || e.matchId == null)) {
            throw new IllegalStateException("Recovery entry has no session identity");
        }
    }

    private static void ensureLoaded() {
        if (loadFailure != null) throw loadFailure;
        if (loaded) return;
        Map<UUID, RecoveryEntry> candidate = new HashMap<>();
        try {
            String raw = journalIo.read(file());
            if (raw != null) {
                JsonObject root = JsonParser.parseString(raw).getAsJsonObject();
                boolean versioned = root.has("schema");
                if (versioned && (!root.get("schema").isJsonPrimitive()
                        || !root.get("schema").getAsJsonPrimitive().isNumber()
                        || !"2".equals(root.get("schema").getAsString()))) {
                    throw new IllegalStateException("Unsupported or non-integral duel recovery schema");
                }
                JsonArray arr = root.getAsJsonArray("entries");
                if (arr == null) throw new IllegalStateException("Missing recovery entries");
                for (JsonElement el : arr) {
                    JsonObject o = el.getAsJsonObject();
                    UUID uuid = UUID.fromString(o.get("playerUuid").getAsString());
                    List<String> items = strings(o.getAsJsonArray("items"));
                    List<String> mods = strings(o.getAsJsonArray("modifiers"));
                    RecoveryEntry e = new RecoveryEntry(uuid, o.get("dimensionId").getAsString(),
                            o.get("x").getAsDouble(), o.get("y").getAsDouble(), o.get("z").getAsDouble(),
                            o.has("yaw") ? o.get("yaw").getAsFloat() : 0,
                            o.has("pitch") ? o.get("pitch").getAsFloat() : 0, items, mods,
                            o.has("pendingVoodooDeath") && o.get("pendingVoodooDeath").getAsBoolean(),
                            o.has("matchEnded") && o.get("matchEnded").getAsBoolean());
                    if (!versioned && (o.has("phase") || o.has("duelId") || o.has("matchId"))) {
                        throw new IllegalStateException("Versioned recovery fields without schema");
                    }
                    if (versioned && !o.has("phase")) throw new IllegalStateException("Missing recovery phase");
                    if (versioned) {
                        e.phase = Phase.valueOf(o.get("phase").getAsString());
                        e.duelId = o.has("duelId") ? o.get("duelId").getAsString() : null;
                        e.matchId = o.has("matchId") ? o.get("matchId").getAsString() : null;
                        e.problem = o.has("problem") ? o.get("problem").getAsString() : "";
                        e.voodooReason = o.has("voodooReason") ? o.get("voodooReason").getAsString() : "loss";
                    }
                    validateEntry(e);
                    if (candidate.put(uuid, e) != null) throw new IllegalStateException("Duplicate recovery player");
                }
            }
            ENTRIES.clear();
            ENTRIES.putAll(candidate);
            loaded = true;
        } catch (Exception ex) {
            loadFailure = new IllegalStateException("Duel recovery journal unreadable; refusing all mutations", ex);
            CowboyLog.LOGGER.error("Failed loading duel recovery journal; original file retained", ex);
            throw loadFailure;
        }
    }

    private static List<String> strings(JsonArray array) {
        if (array == null) throw new IllegalStateException("Missing recovery array");
        List<String> out = new ArrayList<>();
        for (JsonElement el : array) out.add(el.getAsString());
        return out;
    }

    private static void publish(Map<UUID, RecoveryEntry> candidate) {
        try {
            JsonObject root = new JsonObject();
            root.addProperty("schema", 2);
            JsonArray arr = new JsonArray();
            for (RecoveryEntry e : candidate.values()) {
                validateEntry(e);
                JsonObject o = new JsonObject();
                o.addProperty("playerUuid", e.playerUuid.toString());
                o.addProperty("dimensionId", e.dimensionId);
                o.addProperty("x", e.x);
                o.addProperty("y", e.y);
                o.addProperty("z", e.z);
                o.addProperty("yaw", e.yaw);
                o.addProperty("pitch", e.pitch);
                o.add("items", GSON.toJsonTree(e.itemSnbt));
                o.add("modifiers", GSON.toJsonTree(e.modifierIds));
                o.addProperty("pendingVoodooDeath", e.pendingVoodooDeath);
                o.addProperty("matchEnded", e.matchEnded);
                o.addProperty("phase", e.phase.name());
                if (e.duelId != null) o.addProperty("duelId", e.duelId);
                if (e.matchId != null) o.addProperty("matchId", e.matchId);
                o.addProperty("problem", e.problem);
                o.addProperty("voodooReason", e.voodooReason);
                arr.add(o);
            }
            root.add("entries", arr);
            journalIo.write(file(), GSON.toJson(root));
            ENTRIES.clear();
            ENTRIES.putAll(candidate);
        } catch (Exception ex) {
            // AtomicFiles may have replaced the target before a finally/cleanup error. Old memory
            // is not authoritative in that window. Freeze all mutations until explicit reload.
            loaded = false;
            LIVE_PROGRESS.clear();
            loadFailure = new IllegalStateException("Duel recovery commit outcome uncertain; reload/reconciliation required", ex);
            CowboyLog.LOGGER.error("Duel recovery write failed; refusing mutations until journal reload", ex);
            throw loadFailure;
        }
    }
}
