package com.cowboymod.skin;

import com.habitrain.lottery.api.skin.HabiSkinApi;
import com.habitrain.lottery.api.skin.SkinRegistrationTransaction;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Extends the Lottery transaction to this provider's SRE tables and availability flags.
 * SRE 4.3.0 has no public unregister for its two numeric-ID indexes, so the caller must
 * obtain all three tables through the target mod's version-specific Mixin accessor.
 */
public final class SkinProviderScope {
    private static final ThreadLocal<SkinProviderScope> ACTIVE = new ThreadLocal<>();

    private final Map<Availability, Boolean> pendingAvailability = new LinkedHashMap<>();

    private SkinProviderScope() { }

    /** A flag is published only after the entire provider, including effects, succeeds. */
    public static final class Availability {
        private volatile boolean available;

        public boolean isAvailable() {
            return available;
        }
    }

    /** Reject legacy/out-of-scope calls before they mutate either registry. */
    public static void requireActive() {
        if (ACTIVE.get() == null) {
            throw new IllegalStateException("Skin registration requires the whole provider scope");
        }
    }

    public static void availableOnSuccess(Availability availability) {
        requireActive();
        Objects.requireNonNull(availability, "availability");
        ACTIVE.get().pendingAvailability.putIfAbsent(availability, availability.available);
    }

    /**
     * Runs the same mechanism for initial registration and replay. Existing flags remain
     * unchanged until success, so a failed replay retains the last committed availability.
     * The inner Lottery transaction also makes a direct entrypoint invocation atomic;
     * when called by Lottery, its undo log joins the outer remove-provider transaction.
     */
    public static void run(String provider, Runnable registrar) {
        run(provider, new HashMap<>(), new HashMap<>(), new HashMap<>(), registrar);
    }

    public static <S> void run(String provider,
                               Map<String, HashMap<String, S>> skins,
                               Map<String, HashMap<String, Integer>> ids,
                               Map<String, HashMap<Integer, String>> names,
                               Runnable registrar) {
        Objects.requireNonNull(provider, "provider");
        Objects.requireNonNull(registrar, "registrar");
        // This is REGISTRY_LOCK in the pinned Lottery 1.1.66, shared with its transaction.
        synchronized (HabiSkinApi.class) {
            if (ACTIVE.get() != null) {
                throw new IllegalStateException("Nested local skin provider scopes are not supported");
            }
            // Capture every table before any write. Missing/incompatible access fails closed.
            var skinSnapshot = new TableSnapshot<>(skins);
            var idSnapshot = new TableSnapshot<>(ids);
            var nameSnapshot = new TableSnapshot<>(names);
            SkinProviderScope scope = new SkinProviderScope();
            ACTIVE.set(scope);
            try {
                SkinRegistrationTransaction.run(provider, () -> {
                    registrar.run();
                    for (Availability availability : scope.pendingAvailability.keySet()) {
                        availability.available = true;
                    }
                });
            } catch (RuntimeException | Error failure) {
                // Continue restoring other tables even if one restoration itself fails.
                boolean restored = restore(nameSnapshot::restore, failure);
                restored &= restore(idSnapshot::restore, failure);
                restored &= restore(skinSnapshot::restore, failure);
                // If any table could not be restored, don't advertise uncertain state.
                boolean fullyRestored = restored;
                scope.pendingAvailability.forEach((availability, before) ->
                    availability.available = fullyRestored && before);
                throw failure;
            } finally {
                ACTIVE.remove();
            }
        }
    }

    private static boolean restore(Runnable rollback, Throwable failure) {
        try {
            rollback.run();
            return true;
        } catch (RuntimeException | Error rollbackFailure) {
            if (rollbackFailure != failure) {
                failure.addSuppressed(rollbackFailure);
            }
            return false;
        }
    }

    /** Restore child maps in place as model collectors may retain their references. */
    private static final class TableSnapshot<K, L, V> {
        private final Map<K, HashMap<L, V>> table;
        private final Map<K, ChildSnapshot<L, V>> before = new LinkedHashMap<>();

        private TableSnapshot(Map<K, HashMap<L, V>> table) {
            this.table = Objects.requireNonNull(table, "SRE registration table");
            table.forEach((key, values) -> before.put(key, new ChildSnapshot<>(values)));
        }

        private void restore() {
            table.keySet().retainAll(before.keySet());
            before.forEach((key, snapshot) -> {
                snapshot.original.clear();
                snapshot.original.putAll(snapshot.values);
                table.put(key, snapshot.original);
            });
        }
    }

    private static final class ChildSnapshot<K, V> {
        private final HashMap<K, V> original;
        private final HashMap<K, V> values;

        private ChildSnapshot(HashMap<K, V> original) {
            this.original = Objects.requireNonNull(original, "SRE registration child table");
            this.values = new HashMap<>(original);
        }
    }
}
