package com.cowboymod;

import com.cowboymod.knife.client.YiyiBladeWardrobe;
import com.cowboymod.skin.SkinProviderScope;
import com.habitrain.lottery.api.bridge.LotteryPublicQueryAndSkinApi;
import com.habitrain.lottery.api.bridge.LotteryPublicQueryAndSkinApi.WardrobePreviewContext;
import com.habitrain.lottery.api.skin.HabiSkinApi;
import com.habitrain.lottery.api.skin.SkinAnimation;
import com.habitrain.lottery.api.skin.SkinDefinition;
import com.habitrain.lottery.api.skin.SkinEffects;
import com.habitrain.lottery.api.skin.SkinImpactHandler;
import com.habitrain.lottery.api.skin.SkinQuality;
import com.habitrain.lottery.api.skin.SkinRegistrationTransaction;
import com.habitrain.lottery.api.skin.SkinSounds;
import net.minecraft.resources.ResourceLocation;

import java.util.HashMap;
import java.util.Map;

/**
 * Exercises the production provider scope with the real Lottery transaction/registries.
 * Only SRE's three memory tables and registerACustomSkin operation are substituted:
 * a plain JavaExec has no Mixin transformer. No Minecraft server or network is started.
 */
public final class SkinProviderTransactionSelfTest {
    private static final String PROVIDER = "skin_scope_test";
    private static final String TYPE = "knife";
    private static final String FIRST = "scope_first";
    private static final String SECOND = "scope_second";
    private static final SkinImpactHandler IMPACT = context -> { };
    private static final SkinAnimation ANIMATION = SkinAnimation.builder()
        .spin(SkinAnimation.SpinAxis.Y, 9.0F).slots(SkinAnimation.Slot.HELD).build();

    public static void main(String[] args) {
        try {
            laterSkinFailureRestoresWholeProvider();
            partialSreWriteRestoresAllThreeTables();
            effectAndSoundFailuresEscape();
            successfulAndFailedReplayPreserveState();
            failureRestoresPreexistingForeignEntries();
            directScopeInvocationIsAtomic();
            nestedAndOutOfScopeCallsFailClosed();
            rollbackFailureKeepsOriginalAndRestoresOtherTables();
            wardrobeActionOnlyForTheOriginalYiyiBlade();
        } finally {
            HabiSkinApi.clearForTest();
        }
    }

    private static void wardrobeActionOnlyForTheOriginalYiyiBlade() {
        var before = LotteryPublicQueryAndSkinApi.wardrobeWidgetFactories();
        YiyiBladeWardrobe.register();
        var registered = LotteryPublicQueryAndSkinApi.wardrobeWidgetFactories();
        require(registered.size() == before.size() + 1, "Expected one new wardrobe action factory");
        var factory = registered.getLast();
        for (String path : new String[]{"knife/default", "hat/yiyi_blade", "knife/yiyi_holy_blade", "knife/yiyi_blade"}) {
            var context = new WardrobePreviewContext(ResourceLocation.fromNamespaceAndPath("habitrain_lottery", path),
                    500, 300);
            require(factory.apply(context).isPresent() == path.equals("knife/yiyi_blade"),
                    "Incorrect wardrobe action for " + path);
        }
    }

    private static void laterSkinFailureRestoresWholeProvider() {
        HabiSkinApi.clearForTest();
        Tables tables = new Tables();
        SkinProviderScope.Availability first = new SkinProviderScope.Availability();
        SkinProviderScope.Availability second = new SkinProviderScope.Availability();
        RuntimeException failure = new IllegalStateException("later skin failed");
        require(expectFailure(() -> replay(tables, () -> {
            register(tables, FIRST, 11, first);
            SkinEffects.registerImpact(TYPE, FIRST, IMPACT);
            SkinEffects.registerAnimation(TYPE, FIRST, ANIMATION);
            SkinSounds.register(TYPE, FIRST);
            require(!first.isAvailable(), "Earlier skin must remain unpublished inside provider");
            register(tables, SECOND, 22, second);
            throw failure;
        })) == failure, "Original later-skin failure must escape to Lottery");
        require(tables.skins.isEmpty() && tables.ids.isEmpty() && tables.names.isEmpty(),
            "Whole-provider rollback must remove all SRE tables, including new type maps");
        require(!first.isAvailable() && !second.isAvailable(), "Failed provider cannot publish flags");
        require(HabiSkinApi.size() == 0 && SkinEffects.entries().isEmpty(),
            "Lottery definitions/effects must roll back along with SRE");
        require(!SkinSounds.supports(TYPE, FIRST), "Failed provider cannot retain sound support");
    }

    private static void partialSreWriteRestoresAllThreeTables() {
        HabiSkinApi.clearForTest();
        Tables tables = new Tables();
        tables.registerSre("foreign", 99);
        var previousSkins = tables.skins.get(TYPE);
        var previousIds = tables.ids.get(TYPE);
        var previousNames = tables.names.get(TYPE);
        RuntimeException failure = new IllegalStateException("SRE stopped between ID index writes");
        require(expectFailure(() -> replay(tables, () -> {
            HabiSkinApi.register(definition(FIRST, 1));
            tables.skins.get(TYPE).put(FIRST, 1);
            tables.ids.get(TYPE).put(FIRST, 1);
            // Deliberately fail before the inverse index write, as if SRE threw mid-call.
            throw failure;
        })) == failure, "Partial SRE error must escape");
        require(previousSkins == tables.skins.get(TYPE)
                && previousIds == tables.ids.get(TYPE) && previousNames == tables.names.get(TYPE),
            "Rollback must retain previously published child-map identities");
        require(previousSkins.equals(Map.of("foreign", 99))
                && previousIds.equals(Map.of("foreign", 0)) && previousNames.equals(Map.of(0, "foreign")),
            "Partial SRE allocation must leave neither forward nor inverse residue");
        require(HabiSkinApi.size() == 0, "SRE failure must also roll back Lottery definition");
    }

    private static void effectAndSoundFailuresEscape() {
        for (boolean failSound : new boolean[]{false, true}) {
            HabiSkinApi.clearForTest();
            Tables tables = new Tables();
            SkinProviderScope.Availability available = new SkinProviderScope.Availability();
            Throwable thrown = expectFailure(() -> replay(tables, () -> {
                register(tables, FIRST, 10, available);
                SkinEffects.registerAnimation(TYPE, FIRST, ANIMATION);
                if (failSound) {
                    SkinSounds.register(TYPE, "not_registered");
                } else {
                    SkinEffects.registerImpact(TYPE, FIRST, null);
                }
            }));
            require(failSound ? thrown instanceof IllegalArgumentException : thrown instanceof NullPointerException,
                "Real effect/sound registration errors must not be swallowed");
            require(HabiSkinApi.size() == 0 && SkinEffects.entries().isEmpty()
                    && tables.skins.isEmpty() && tables.ids.isEmpty() && tables.names.isEmpty(),
                "Effect/sound failure must roll back previous definition, animation and SRE writes");
            require(!available.isAvailable(), "Effect/sound failure must not publish availability");
        }
    }

    private static void successfulAndFailedReplayPreserveState() {
        HabiSkinApi.clearForTest();
        Tables tables = new Tables();
        SkinProviderScope.Availability first = new SkinProviderScope.Availability();
        SkinProviderScope.Availability second = new SkinProviderScope.Availability();
        Runnable registrar = () -> {
            register(tables, FIRST, 10, first);
            SkinEffects.registerImpact(TYPE, FIRST, IMPACT);
            SkinEffects.registerAnimation(TYPE, FIRST, ANIMATION);
            SkinSounds.register(TYPE, FIRST);
        };
        replay(tables, registrar);
        require(first.isAvailable() && HabiSkinApi.providerOf(TYPE, FIRST).orElseThrow().equals(PROVIDER),
            "Successful scope must publish availability and retain provider ownership");
        require(tables.ids.get(TYPE).get(FIRST) == 0 && FIRST.equals(tables.names.get(TYPE).get(0)),
            "Successful scope must allocate both ID indexes");
        replay(tables, registrar);
        require(HabiSkinApi.size() == 1 && tables.ids.get(TYPE).size() == 1
                && tables.names.get(TYPE).size() == 1 && SkinSounds.supports(TYPE, FIRST),
            "Successful replay must not duplicate definitions, IDs or sound declarations");

        Error failure = new LinkageError("later provider step incompatible");
        require(expectFailure(() -> replay(tables, () -> {
            register(tables, FIRST, 90, first);
            SkinEffects.registerImpact(TYPE, FIRST, context -> { });
            SkinEffects.registerAnimation(TYPE, FIRST, SkinAnimation.builder().build());
            register(tables, SECOND, 20, second);
            throw failure;
        })) == failure, "Errors must propagate unchanged, not become logged success");
        require(first.isAvailable() && !second.isAvailable(), "Failed replay must restore last committed flags");
        require(HabiSkinApi.find(TYPE, FIRST).orElseThrow().equals(definition(FIRST, 10))
                && HabiSkinApi.find(TYPE, SECOND).isEmpty(), "Outer Lottery rollback must restore old catalogue");
        require(SkinSounds.supports(TYPE, FIRST) && SkinEffects.impactByEntry(TYPE + "/" + FIRST) == IMPACT
                && SkinEffects.animationByEntry(TYPE + "/" + FIRST).orElseThrow().equals(ANIMATION),
            "Failed replay must restore old effects and sound support");
        require(tables.skins.get(TYPE).equals(Map.of(FIRST, 10))
                && tables.ids.get(TYPE).equals(Map.of(FIRST, 0))
                && tables.names.get(TYPE).equals(Map.of(0, FIRST)),
            "Failed replay must restore old colors and both numeric-ID indexes");
        // Retry after the failed replay: SECOND must reuse 1, not leak a stale allocated ID.
        replay(tables, () -> {
            registrar.run();
            register(tables, SECOND, 20, second);
        });
        require(second.isAvailable() && tables.ids.get(TYPE).get(SECOND) == 1
                && SECOND.equals(tables.names.get(TYPE).get(1)), "Recovery replay must allocate deterministic IDs");
    }

    private static void failureRestoresPreexistingForeignEntries() {
        HabiSkinApi.clearForTest();
        Tables tables = new Tables();
        tables.registerSre(FIRST, 7);
        SkinRegistrationTransaction.run("foreign_provider", () -> HabiSkinApi.register(definition(FIRST, 7)));
        SkinProviderScope.Availability available = new SkinProviderScope.Availability();
        RuntimeException failure = new IllegalStateException("failure after identical foreign definition");
        expectFailure(() -> replay(tables, () -> {
            register(tables, FIRST, 7, available);
            tables.skins.get(TYPE).put(FIRST, 88);
            throw failure;
        }));
        require(HabiSkinApi.providerOf(TYPE, FIRST).orElseThrow().equals("foreign_provider")
                && HabiSkinApi.find(TYPE, FIRST).orElseThrow().equals(definition(FIRST, 7)),
            "Rollback must not unregister an identical definition owned by another provider");
        require(tables.skins.get(TYPE).get(FIRST) == 7 && tables.ids.get(TYPE).get(FIRST) == 0
                && FIRST.equals(tables.names.get(TYPE).get(0)) && !available.isAvailable(),
            "Preexisting SRE state must survive failure unchanged");
    }

    private static void directScopeInvocationIsAtomic() {
        HabiSkinApi.clearForTest();
        Tables tables = new Tables();
        SkinProviderScope.Availability available = new SkinProviderScope.Availability();
        expectFailure(() -> runLocal(tables, () -> {
            register(tables, FIRST, 10, available);
            SkinSounds.register(TYPE, FIRST);
            throw new IllegalStateException("direct entrypoint invocation failed");
        }));
        require(!available.isAvailable() && tables.skins.isEmpty() && tables.ids.isEmpty()
                && tables.names.isEmpty() && HabiSkinApi.size() == 0 && !SkinSounds.supports(TYPE, FIRST),
            "Inner Lottery transaction must also protect direct provider invocation");
        runLocal(tables, () -> register(tables, FIRST, 10, available));
        require(available.isAvailable() && HabiSkinApi.providerOf(TYPE, FIRST).orElseThrow().equals(PROVIDER),
            "Direct successful invocation must retain provider ownership and publish availability");
    }

    private static void nestedAndOutOfScopeCallsFailClosed() {
        HabiSkinApi.clearForTest();
        require(expectFailure(SkinProviderScope::requireActive) instanceof IllegalStateException,
            "Legacy calls outside provider must fail before mutation");
        require(expectFailure(() -> SkinProviderScope.availableOnSuccess(new SkinProviderScope.Availability()))
                instanceof IllegalStateException, "Availability must not bypass provider commit");
        Tables tables = new Tables();
        boolean[] invoked = {false};
        require(expectFailure(() -> SkinProviderScope.run(PROVIDER, tables.skins, null, tables.names,
                () -> invoked[0] = true)) instanceof NullPointerException && !invoked[0],
            "Missing ID-table bridge must fail before invoking registrations");
        expectFailure(() -> replay(tables, () -> {
            register(tables, FIRST, 10, new SkinProviderScope.Availability());
            runLocal(tables, () -> { });
        }));
        require(HabiSkinApi.size() == 0 && tables.skins.isEmpty() && tables.ids.isEmpty() && tables.names.isEmpty(),
            "Rejected nested scope must not partially commit outer changes");
        replay(tables, () -> register(tables, FIRST, 10, new SkinProviderScope.Availability()));
        require(HabiSkinApi.size() == 1, "Failure must release thread-local scope for a later retry");
    }

    private static void rollbackFailureKeepsOriginalAndRestoresOtherTables() {
        HabiSkinApi.clearForTest();
        Tables tables = new Tables();
        BrokenNames names = new BrokenNames();
        tables.names.put(TYPE, names);
        SkinProviderScope.Availability available = new SkinProviderScope.Availability();
        replay(tables, () -> register(tables, FIRST, 10, available));
        require(available.isAvailable(), "Fixture must start with a committed skin");
        RuntimeException failure = new IllegalStateException("original registration failure");
        require(expectFailure(() -> replay(tables, () -> {
            register(tables, FIRST, 20, available);
            names.failClear = true;
            throw failure;
        })) == failure, "Rollback error must not mask the registration failure");
        require(failure.getSuppressed().length == 1
                && "rollback name index failed".equals(failure.getSuppressed()[0].getMessage()),
            "Rollback failure must remain visible for operator diagnosis");
        require(tables.skins.get(TYPE).equals(Map.of(FIRST, 10))
                && tables.ids.get(TYPE).equals(Map.of(FIRST, 0))
                && HabiSkinApi.find(TYPE, FIRST).orElseThrow().equals(definition(FIRST, 10)),
            "One rollback failure must not skip the other tables or Lottery rollback");
        require(!available.isAvailable(), "Uncertain SRE state must fail closed even after an earlier success");
    }

    private static SkinDefinition definition(String id, int color) {
        return SkinDefinition.builder(TYPE, id, color).quality(SkinQuality.RED).build();
    }

    private static void register(Tables tables, String id, int color, SkinProviderScope.Availability flag) {
        SkinProviderScope.requireActive();
        SkinProviderScope.availableOnSuccess(flag); // Match production: track even if the first API throws.
        HabiSkinApi.register(definition(id, color));
        tables.registerSre(id, color);
    }

    /** Mirrors Lottery bootstrap's removeProvider + entrypoint outer transaction. */
    private static void replay(Tables tables, Runnable registrar) {
        SkinRegistrationTransaction.run(PROVIDER, () -> {
            HabiSkinApi.removeProvider(PROVIDER);
            runLocal(tables, registrar);
        });
    }

    private static void runLocal(Tables tables, Runnable registrar) {
        SkinProviderScope.run(PROVIDER, tables.skins, tables.ids, tables.names, registrar);
    }

    /** SRE registerACustomSkin's three writes; only the Skin value is replaced by a color. */
    private static final class Tables {
        private final HashMap<String, HashMap<String, Integer>> skins = new HashMap<>();
        private final HashMap<String, HashMap<String, Integer>> ids = new HashMap<>();
        private final HashMap<String, HashMap<Integer, String>> names = new HashMap<>();

        private void registerSre(String id, int color) {
            skins.computeIfAbsent(TYPE, key -> new HashMap<>()).put(id, color);
            ids.computeIfAbsent(TYPE, key -> new HashMap<>());
            names.computeIfAbsent(TYPE, key -> new HashMap<>());
            if (!ids.get(TYPE).containsKey(id)) {
                int number = ids.get(TYPE).size();
                ids.get(TYPE).put(id, number);
                names.get(TYPE).put(number, id);
            }
        }
    }

    private static final class BrokenNames extends HashMap<Integer, String> {
        private boolean failClear;

        @Override
        public void clear() {
            if (failClear) throw new IllegalStateException("rollback name index failed");
            super.clear();
        }
    }

    private static Throwable expectFailure(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException | Error failure) {
            return failure;
        }
        throw new AssertionError("Expected registration failure");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
