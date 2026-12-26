package com.cowboymod.client;

import com.cowboymod.WesternCowboyComponent.DuelState;
import com.cowboymod.network.CowboyDuelRulesS2C;
import com.cowboymod.network.CowboyDuelSyncS2C;

/**
 * Client-only cache for duel HUD countdown, timer, cooldown, and shield layers.
 * HUD state resets per match. Server rules persist until the connection ends.
 */
public final class CowboyDuelClientState {
    private static DuelState duelState = DuelState.IDLE;
    private static int countdownTicks = 0;
    private static int duelTimerTicks = 0;
    private static int cooldownTicks = 0;
    private static int shieldLayers = 0;

    private static CowboyDuelRulesS2C rules = CowboyDuelRulesS2C.DEFAULTS;

    private CowboyDuelClientState() {}

    public static CowboyDuelRulesS2C rules() {
        return rules;
    }

    public static void setRules(CowboyDuelRulesS2C payload) {
        rules = payload;
    }

    public static void apply(CowboyDuelSyncS2C payload) {
        DuelState[] values = DuelState.values();
        int idx = payload.stateOrdinal();
        duelState = (idx >= 0 && idx < values.length) ? values[idx] : DuelState.IDLE;
        countdownTicks = Math.max(0, payload.countdownTicks());
        duelTimerTicks = Math.max(0, payload.duelTimerTicks());
        cooldownTicks = Math.max(0, payload.cooldownTicks());
        shieldLayers = Math.max(0, payload.shieldLayers());
    }

    public static void tickClient() {
        if (duelState == DuelState.IDLE && cooldownTicks > 0) {
            cooldownTicks--;
        } else if (duelState == DuelState.COUNTDOWN && countdownTicks > 0) {
            countdownTicks--;
        } else if (duelState == DuelState.FIGHTING && duelTimerTicks > 0) {
            duelTimerTicks--;
        }
    }

    public static void clear() {
        duelState = DuelState.IDLE;
        countdownTicks = 0;
        duelTimerTicks = 0;
        cooldownTicks = 0;
        shieldLayers = 0;
    }

    public static DuelState getDuelState() {
        return duelState;
    }

    public static int getCountdownTicks() {
        return countdownTicks;
    }

    public static int getDuelTimerTicks() {
        return duelTimerTicks;
    }

    public static int getCooldownTicks() {
        return cooldownTicks;
    }

    public static int getShieldLayers() {
        return shieldLayers;
    }
}
