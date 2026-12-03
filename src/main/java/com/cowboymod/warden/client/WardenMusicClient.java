package com.cowboymod.warden.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;

/**
 * 监守者专属音乐（用户 2026-10-20 改版）：愤怒 ≥600 时全场循环播放原版监守者的
 * 5 种 roar（{@code mob/warden/roar_1} ~ {@code roar_5}），按 1→2→3→4→5 顺序循环，
 * 掉下 600 立即停止。
 *
 * <p>原版 {@code entity.warden.roar} 本身是一个事件、随机抽 5 个变体之一；这里通过
 * {@code assets/western_cowboy/sounds.json} 给每个变体建立独立事件
 * （{@code western_cowboy:warden_roar_1..5}），从而可以确定性地按 1~5 轮播。
 *
 * <p>用 {@code relative + Attenuation.NONE} 的非定位音：无论玩家在车厢哪一端、
 * 距离监守者多远，听到的音量一致；开始/停止仍由服务端的开始/停止包精确控制。
 */
public final class WardenMusicClient {
    private WardenMusicClient() {}

    /** 五个独立事件：别名到原版 roar_1.ogg ~ roar_5.ogg。 */
    private static final SoundEvent[] ROARS = new SoundEvent[5];
    /**
     * 每个 roar 的实际时长（tick，向上取整 +1t 余量）。
     * 原版 ogg 实测：3.3126 / 3.2747 / 3.3574 / 3.2747 / 4.0498 秒。
     */
    private static final int[] ROAR_TICKS = {67, 66, 68, 66, 82};

    static {
        for (int i = 0; i < ROARS.length; i++) {
            ROARS[i] = SoundEvent.createVariableRangeEvent(ResourceLocation.fromNamespaceAndPath(
                    "western_cowboy", "warden_roar_" + (i + 1)));
        }
    }

    private static WardenRoar sound;
    private static boolean active;
    private static int nextIndex;
    private static long nextAtTick;

    public static void start() {
        // 幂等：重复的开始包不重开、不叠加第二份音乐
        if (active) return;
        active = true;
        nextIndex = 0;
        sound = null;
        nextAtTick = 0L;
        playNext();
    }

    public static void stop() {
        active = false;
        if (sound != null) {
            Minecraft.getInstance().getSoundManager().stop(sound);
            sound = null;
        }
        nextIndex = 0;
    }

    /** 每 client tick：当前 roar 播完（按原版文件时长）后自动切下一种，5 种循环。 */
    public static void tick() {
        if (!active) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.getSoundManager() == null) {
            stop();
            return;
        }
        long now = mc.level.getGameTime();
        if (now < nextAtTick) return;
        if (sound != null) {
            mc.getSoundManager().stop(sound);
            sound = null;
        }
        playNext();
    }

    private static void playNext() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.getSoundManager() == null) return;
        int index = nextIndex;
        nextIndex = (index + 1) % ROARS.length;
        WardenRoar roar = new WardenRoar(ROARS[index]);
        sound = roar;
        nextAtTick = mc.level == null ? 0L : mc.level.getGameTime() + ROAR_TICKS[index];
        mc.getSoundManager().play(roar);
    }

    /** 单次播放的原版监守者 roar（非定位、不分音乐分类）。 */
    private static final class WardenRoar extends AbstractTickableSoundInstance {
        private WardenRoar(SoundEvent event) {
            // 走 MASTER 而不是 MUSIC：MUSIC 分类会被玩家「音乐」音量滑块整体压掉，
            // 很多人音乐滑块很低/为 0，导致 ≥600 的专属音乐完全听不见（2026-10-20 反馈）。
            // MASTER 只受主音量影响，保证全场都能听到。
            super(event, SoundSource.MASTER, SoundInstance.createUnseededRandom());
            this.looping = false; // 单次播放；轮播由 WardenMusicClient.tick() 驱动
            this.delay = 0;
            // 3.4.37 用户口径：600 怒以上专属音效改为「最开始（0.75 之前）的 1/3」。
            // 3.4.39 再改「到现在这一版的一半」→ 1/6（3.4.24 曾把 0.75 提到 1.0）。
            this.volume = 1.0F / 6.0F;
            this.pitch = 1.0F;
            this.relative = true;
            this.attenuation = SoundInstance.Attenuation.NONE;
        }

        @Override
        public void tick() {
            // 切换由 WardenMusicClient.tick() 按文件时长驱动，这里无需做任何事。
        }

        @Override
        public boolean canStartSilent() {
            return true;
        }
    }
}
