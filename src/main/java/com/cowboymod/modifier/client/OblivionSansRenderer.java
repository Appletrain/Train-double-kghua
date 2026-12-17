package com.cowboymod.modifier.client;

import com.cowboymod.CowboyMod;
import com.cowboymod.modifier.CowboyModifiers;
import com.cowboymod.modifier.ModifierUtil;
import io.wifi.starrailexpress.cca.SREPlayerMoodComponent;
import io.wifi.starrailexpress.client.SansRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.player.LocalPlayer;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/**
 * 忘忧：去掉「低理智变暗」两处客户端表现（替代 SansRendererOblivionMixin）。
 *
 * <p>用 SRE 公开的扩展点：{@code SansRenderer.instance} 是公开可替换的静态实例，
 * {@code tick} / {@code renderPostProcess} 是公开非 final 方法，子类重写这两个入口，
 * 在本地玩家持有忘忧时把自己的理智值临时伪装成满分（只改客户端内存字段，不动玩法/同步），
 * 让上游自己的阈值判断跳过低理智后处理与血丝全屏遮罩，再原样恢复。全程不改上游字节码。</p>
 */
public final class OblivionSansRenderer extends SansRenderer {

    private static final String[] GUARDED_FIELDS = {
            "m_flashTimer", "m_flashSanityGain", "m_arrowTimer", "m_sanityGain",
            "m_btAlpha", "m_btGainedAlpha", "m_btDelay", "m_btTimer"
    };

    private static boolean reflectTried;
    private static Field moodField;
    private static List<Field> guardedFields = List.of();

    private OblivionSansRenderer() {}

    public static void install() {
        // 延迟到第一个客户端 tick 再替换实例，确保 Minecraft.getInstance() 已就绪
        // （SansRenderer 构造函数会捕获 Minecraft 实例）。
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.START_CLIENT_TICK.register(client -> {
            if (client == null) return;
            try {
                if (SansRenderer.instance instanceof OblivionSansRenderer) return;
                SansRenderer.instance = new OblivionSansRenderer();
            } catch (Throwable t) {
                if (!warned) {
                    warned = true;
                    CowboyMod.LOGGER.warn("[oblivion] 无法替换 SansRenderer 实例，忘忧视觉效果退回原版", t);
                }
            }
        });
    }

    private static boolean warned;

    @Override
    public void tick(LocalPlayer player, GuiGraphics graphics, float delta) {
        SREPlayerMoodComponent mood = oblivionMood(player);
        if (mood == null) {
            super.tick(player, graphics, delta);
            return;
        }
        if (!ensureReflection()) {
            super.tick(player, graphics, delta);
            return;
        }
        float[] saved = saveGuarded();
        float oldMood = mood.getMood();
        try {
            setMoodRaw(mood, 1.0F);
            super.tick(player, graphics, delta);
        } finally {
            setMoodRaw(mood, oldMood);
            restoreGuarded(saved);
        }
    }

    @Override
    public void renderPostProcess(float partialTicks) {
        LocalPlayer player = Minecraft.getInstance().player;
        SREPlayerMoodComponent mood = oblivionMood(player);
        if (mood == null || !ensureReflection()) {
            super.renderPostProcess(partialTicks);
            return;
        }
        float oldMood = mood.getMood();
        try {
            setMoodRaw(mood, 1.0F);
            super.renderPostProcess(partialTicks);
        } finally {
            setMoodRaw(mood, oldMood);
        }
    }

    private static SREPlayerMoodComponent oblivionMood(LocalPlayer player) {
        if (player == null) return null;
        if (!ModifierUtil.has(player, CowboyModifiers.OBLIVION)) return null;
        return SREPlayerMoodComponent.KEY.getNullable(player);
    }

    private static boolean ensureReflection() {
        if (reflectTried) return moodField != null && !guardedFields.isEmpty();
        reflectTried = true;
        try {
            Field mood = SREPlayerMoodComponent.class.getDeclaredField("mood");
            mood.setAccessible(true);
            moodField = mood;
            List<Field> guarded = new ArrayList<>();
            for (String name : GUARDED_FIELDS) {
                try {
                    Field f = SansRenderer.class.getDeclaredField(name);
                    f.setAccessible(true);
                    guarded.add(f);
                } catch (NoSuchFieldException ignored) {
                }
            }
            guardedFields = guarded;
            return true;
        } catch (Throwable t) {
            CowboyMod.LOGGER.warn("[oblivion] 忘忧视觉屏蔽反射初始化失败（退回原版表现）", t);
            return false;
        }
    }

    private static void setMoodRaw(SREPlayerMoodComponent mood, float value) {
        try {
            moodField.setFloat(mood, value);
        } catch (Throwable ignored) {
        }
    }

    private float[] saveGuarded() {
        float[] values = new float[guardedFields.size()];
        for (int i = 0; i < values.length; i++) {
            try {
                values[i] = guardedFields.get(i).getFloat(this);
            } catch (Throwable ignored) {
            }
        }
        return values;
    }

    private void restoreGuarded(float[] values) {
        if (values == null) return;
        for (int i = 0; i < guardedFields.size() && i < values.length; i++) {
            try {
                guardedFields.get(i).setFloat(this, values[i]);
            } catch (Throwable ignored) {
            }
        }
    }
}
