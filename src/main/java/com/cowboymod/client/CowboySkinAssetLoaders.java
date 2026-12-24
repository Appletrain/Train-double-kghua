package com.cowboymod.client;

import com.cowboymod.CowboyMod;
import com.cowboymod.grenade.YuebingGrenade;
import com.cowboymod.grenade.client.YuebingAnimClient;
import com.cowboymod.knife.KgRevolver;
import com.cowboymod.knife.KgSword;
import com.cowboymod.knife.NewYearRevolver;
import com.cowboymod.knife.YiyiBlade;
import com.cowboymod.knife.YiyiHolyBlade;
import com.cowboymod.knife.client.KgRevolverClient;
import com.cowboymod.knife.client.KgSwordClient;
import com.cowboymod.knife.client.NewYearRevolverClient;
import com.cowboymod.knife.client.YiyiBladeClient;
import com.cowboymod.knife.client.YiyiHolyBladeClient;
import com.habitrain.lottery.api.skin.SkinDefinition;
import com.habitrain.lottery.api.skin.client.asset.AssetBudgetHints;
import com.habitrain.lottery.api.skin.client.asset.ManagedSkinAsset;
import com.habitrain.lottery.api.skin.client.asset.PreparedAsset;
import com.habitrain.lottery.api.skin.client.asset.SkinAssetApi;
import com.habitrain.lottery.api.skin.client.asset.SkinAssetKey;
import com.kghua.npcai.data.NpcModelData;
import net.fabricmc.fabric.api.client.model.loading.v1.ModelLoadingPlugin;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Integrates {@code western_cowboy}'s 8 custom baked-{@code .txt} animated weapon skins into
 * {@code habitrain_lottery}'s {@link SkinAssetApi} on-demand streaming lifecycle.
 *
 * <p>Background IO threads parse each skin's baked animation clips via
 * {@link NpcModelData#loadUncached(ResourceLocation)}; render-thread commit publishes them into
 * {@link NpcModelData#putCached(ResourceLocation, NpcModelData.Model)}; eviction releases every
 * clip via {@link NpcModelData#evict(ResourceLocation)} so unused weapon animations never pin
 * permanent JVM heap.</p>
 */
public final class CowboySkinAssetLoaders {
    private static final AtomicBoolean REGISTERED = new AtomicBoolean(false);
    private static final Map<String, List<ResourceLocation>> CLIPS_BY_ENTRY = buildClipTable();
    private static final List<ResourceLocation> ITEM_MODELS = List.of(
            ResourceLocation.fromNamespaceAndPath("starrailexpress", "item/skins/knife/yiyi_blade"),
            ResourceLocation.fromNamespaceAndPath("starrailexpress", "item/skins/bat/yiyi_holy_blade"),
            ResourceLocation.fromNamespaceAndPath("starrailexpress", "item/skins/revolver/kg_revolver"),
            ResourceLocation.fromNamespaceAndPath("starrailexpress", "item/skins/revolver/newyear_midnight"),
            ResourceLocation.fromNamespaceAndPath("starrailexpress", "item/skins/revolver/newyear_lantern"),
            ResourceLocation.fromNamespaceAndPath("starrailexpress", "item/skins/revolver/newyear_crimson"),
            ResourceLocation.fromNamespaceAndPath("starrailexpress", "item/skins/bat/kg_sword"),
            ResourceLocation.fromNamespaceAndPath("starrailexpress", "item/skins/grenade/yuebing"));

    private CowboySkinAssetLoaders() {
    }

    public static void register() {
        if (!REGISTERED.compareAndSet(false, true)) {
            return;
        }
        SkinAssetApi.registerLoader(
                CowboyMod.MOD_ID,
                CowboySkinAssetLoaders::matches,
                CowboySkinAssetLoaders::prepareAsync);

        // Keep base item models available for hotbar/inventory/wardrobe 3D fallback while skipping
        // duplicate _in_hand models (first/third-person rendering uses baked .txt clips).
        ModelLoadingPlugin.register(context -> {
            if (!SkinAssetApi.isOnDemandEnabled()) {
                return;
            }
            context.addModels(ITEM_MODELS);
        });
    }

    private static boolean matches(SkinDefinition def) {
        if (def == null) {
            return false;
        }
        return CLIPS_BY_ENTRY.containsKey(def.type() + "/" + def.id());
    }

    private static PreparedCowboyWeapon prepareAsync(
            SkinAssetKey key, ResourceManager resources, AssetBudgetHints hints) throws IOException {
        List<ResourceLocation> clips = CLIPS_BY_ENTRY.get(key.skinEntry());
        if (clips == null || clips.isEmpty()) {
            throw new IOException("Unknown western_cowboy skin entry: " + key.skinEntry());
        }
        Map<ResourceLocation, NpcModelData.Model> loaded = new LinkedHashMap<>(clips.size() * 2);
        long heapBytes = 0L;
        for (ResourceLocation rl : clips) {
            NpcModelData.Model model = NpcModelData.loadUncached(rl);
            loaded.put(rl, model);
            heapBytes += estimateModelHeapBytes(model);
        }
        return new PreparedCowboyWeapon(loaded, heapBytes);
    }

    private static long estimateModelHeapBytes(NpcModelData.Model model) {
        if (model == null || model.isEmpty()) {
            return 4096L;
        }
        long polyCount = 0L;
        for (NpcModelData.Group group : model.groups()) {
            if (group != null && group.quads() != null) {
                polyCount += group.quads().size();
            }
        }
        long trackCount = model.allTracks() == null ? 0L : model.allTracks().length;
        // Each Poly holds 12+8 floats + object headers (~160 bytes); each Track ~1 KiB average.
        return Math.max(8192L, polyCount * 160L + trackCount * 1024L + (long) model.bones().length * 128L);
    }

    private static Map<String, List<ResourceLocation>> buildClipTable() {
        Map<String, List<ResourceLocation>> map = new LinkedHashMap<>();
        map.put(YiyiBlade.ENTRY, List.of(
                YiyiBladeClient.HOLD, YiyiBladeClient.DRAW, YiyiBladeClient.RAISE,
                YiyiBladeClient.RAISE_LOOP, YiyiBladeClient.LOWER, YiyiBladeClient.ATTACK));
        map.put(YiyiHolyBlade.ENTRY, List.of(
                YiyiHolyBladeClient.IDLE, YiyiHolyBladeClient.DRAW, YiyiHolyBladeClient.SWING));
        map.put(KgRevolver.ENTRY, List.of(
                KgRevolverClient.DRAW, KgRevolverClient.FIRE, KgRevolverClient.MELEE));
        for (NewYearRevolver.Variant v : NewYearRevolver.Variant.values()) {
            map.put(v.entry, List.of(
                    NewYearRevolverClient.clip(v, "draw"),
                    NewYearRevolverClient.clip(v, "fire"),
                    NewYearRevolverClient.clip(v, "idle")));
        }
        map.put(KgSword.ENTRY, List.of(
                KgSwordClient.DRAW, KgSwordClient.SWING1, KgSwordClient.SWING2,
                KgSwordClient.SWING3, KgSwordClient.SWING4));
        map.put(YuebingGrenade.ENTRY, List.of(
                YuebingAnimClient.HOLD, YuebingAnimClient.CHARGE_START, YuebingAnimClient.CHARGE_LOOP,
                YuebingAnimClient.THROW, YuebingAnimClient.FLY, YuebingAnimClient.BOOM));
        return Map.copyOf(map);
    }

    private static final class PreparedCowboyWeapon implements PreparedAsset<CowboyWeaponAsset> {
        private Map<ResourceLocation, NpcModelData.Model> loaded;
        private final long heapBytes;

        PreparedCowboyWeapon(Map<ResourceLocation, NpcModelData.Model> loaded, long heapBytes) {
            this.loaded = loaded;
            this.heapBytes = heapBytes;
        }

        @Override
        public CowboyWeaponAsset commitOnRenderThread(TextureManager textures) {
            Map<ResourceLocation, NpcModelData.Model> publish = this.loaded;
            this.loaded = null;
            List<ResourceLocation> keys = List.of();
            if (publish != null) {
                for (Map.Entry<ResourceLocation, NpcModelData.Model> entry : publish.entrySet()) {
                    NpcModelData.putCached(entry.getKey(), entry.getValue());
                }
                keys = List.copyOf(publish.keySet());
            }
            return new CowboyWeaponAsset(keys, heapBytes);
        }

        @Override
        public long estimatedUploadBytes() {
            return 0L;
        }

        @Override
        public void close() {
            this.loaded = null;
        }
    }

    private static final class CowboyWeaponAsset implements ManagedSkinAsset {
        private final List<ResourceLocation> clipKeys;
        private final long heapBytes;

        CowboyWeaponAsset(List<ResourceLocation> clipKeys, long heapBytes) {
            this.clipKeys = clipKeys;
            this.heapBytes = heapBytes;
        }

        @Override
        public long estimatedVramBytes() {
            return 0L;
        }

        @Override
        public long estimatedHeapBytes() {
            return heapBytes;
        }

        @Override
        public void unload(TextureManager textures) {
            for (ResourceLocation rl : clipKeys) {
                NpcModelData.evict(rl);
            }
        }
    }
}
