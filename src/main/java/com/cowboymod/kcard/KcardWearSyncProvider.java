package com.cowboymod.kcard;

import com.google.gson.Gson;
import com.habitrain.core.api.PlayerSyncProvider;
import com.kghua.npcai.data.AtomicFiles;
import com.kghua.npcai.data.NpcAiPaths;
import net.minecraft.nbt.*;
import net.minecraft.server.level.ServerPlayer;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Read just the wear component. Imports wait for the owner's next join. */
public final class KcardWearSyncProvider implements PlayerSyncProvider {
    private static final Gson GSON = new Gson();
    private record Wear(String key, byte slot) {
        Wear {
            if (key == null || (!key.isEmpty() && KcardVariant.fromKey(key) == null) || slot < 0 || slot > 2)
                throw new IllegalArgumentException("Invalid K card");
        }
    }
    public String id() { return "kcard"; }
    private static Path pending(UUID id) { return NpcAiPaths.resolve("sync-wear", id + ".json"); }
    public Map<UUID, Long> discover(Path world) throws IOException {
        var found = new HashMap<UUID, Long>();
        for (String suffix : List.of(".dat", ".json")) {
            Path dir = world.resolve(suffix.equals(".dat") ? "playerdata" : "npctalltome/sync-wear");
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) continue;
            try (var files = Files.newDirectoryStream(dir, "*" + suffix)) {
                for (var file : files) {
                    String name = file.getFileName().toString();
                    if (name.length() != 36 + suffix.length()) continue;
                    try {
                        UUID id = UUID.fromString(name.substring(0, 36));
                        if (name.equals(id + suffix)) found.put(id, Files.getLastModifiedTime(file).toMillis());
                    } catch (IllegalArgumentException ignored) { }
                }
            }
        }
        return found;
    }
    public Snapshot read(Path world, UUID id) throws IOException {
        if (!world.resolve("npctalltome").equals(NpcAiPaths.root())) throw new IOException("Unbound NPC store");
        Path file = pending(id);
        if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
            return new Snapshot(Files.getLastModifiedTime(file).toMillis(), Files.readString(file));
        file = world.resolve("playerdata").resolve(id + ".dat");
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
        var player = NbtIo.readCompressed(file, NbtAccounter.create(16L << 20));
        var tag = player.getCompound("cardinal_components").getCompound("western_cowboy:kcard_wear");
        Wear wear = tag.contains("Variant") ? new Wear(KcardVariant.CODEC.parse(NbtOps.INSTANCE, tag.get("Variant"))
                .getOrThrow().key(), tag.getByte("Slot")) : new Wear("", (byte) 0);
        return new Snapshot(Files.getLastModifiedTime(file).toMillis(), GSON.toJson(wear));
    }
    public void write(Path world, UUID id, String json) throws IOException {
        AtomicFiles.writeString(pending(id), GSON.toJson(Objects.requireNonNull(GSON.fromJson(json, Wear.class))));
    }
    static void onJoin(ServerPlayer player) {
        Path file = pending(player.getUUID());
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return;
        try {
            var wear = GSON.fromJson(Files.readString(file), Wear.class);
            var component = KcardWearComponent.KEY.getNullable(player);
            if (component == null) return;
            if (wear.key.isEmpty()) component.clearWear();
            else KcardSummonService.handleWear(player, KcardVariant.fromKey(wear.key), wear.slot);
            Files.delete(file);
        } catch (RuntimeException | IOException e) {
            com.kghua.npcai.NpcAiMod.LOGGER.error("Cannot restore K card for {}", player.getUUID(), e);
        }
    }
}
