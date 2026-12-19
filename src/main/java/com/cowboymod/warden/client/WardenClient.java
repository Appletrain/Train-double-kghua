package com.cowboymod.warden.client;

import com.cowboymod.warden.WardenConstants;
import com.cowboymod.warden.network.WardenSoundPayload;
import io.wifi.starrailexpress.api.SRERole;
import io.wifi.starrailexpress.api.role.RoleClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 监守者客户端状态（方案 §8）。
 *
 * - 每 4t 收一次服务端快照：事件化声音圆圈（固定坐标+剩余时间） / 小范围轮廓 / 技能显形；
 * - 渲染 mixin 只读本类，保持无状态注入（不修改实体 metadata，不会被服务端覆盖）；
 * - 只有本地玩家是监守者（且未在旁观）时才生效。
 */
public final class WardenClient {
    private WardenClient() {}

    /** 一条事件化圆圈：固定世界坐标 + 本地到期 gameTime（同 id 不重复刷新）。 */
    public record RippleView(UUID target, double x, double y, double z, long endTick) {}

    private static final Map<Integer, RippleView> RIPPLES = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> SMALL_UNTIL = new HashMap<>();
    private static final Map<UUID, Long> REVEAL_UNTIL = new HashMap<>();

    /** 3.4.47：HUD 每帧遍历用的快照，只在 RIPPLES 变化时重建（原本每帧 List.copyOf）。 */
    private static List<RippleView> rippleSnapshot = List.of();
    private static boolean rippleSnapshotDirty = true;

    /** 每 client tick 刷新一次，供渲染热路径直接读取 */
    private static boolean wardenView;
    /** 深暗之域全黑状态（3.4.46：服务端下发，不再看头盔栏物品）。 */
    private static boolean veilActive;

    public static void tick() {
        // 与角色无关：离开对局/退回标题时立刻撤销全黑，避免静态状态残留到下一局。
        Minecraft tickMc = Minecraft.getInstance();
        if (tickMc.player == null || tickMc.level == null
                || RoleClient.game() == null || !RoleClient.game().isRunning()) {
            veilActive = false;
        }
        // 音乐与本人是否监守者无关：≥600 时全场玩家都要听到，所以放在 wardenView 门之前。
        WardenMusicClient.tick();
        wardenView = computeWardenView();
        WardenVoiceClientState.update(wardenView, Minecraft.getInstance().player);
        if (!wardenView) {
            clearAll();
            return;
        }
        long now = now();
        if (RIPPLES.values().removeIf(view -> view.endTick() <= now)) {
            rippleSnapshotDirty = true;
        }
        prune(SMALL_UNTIL, now);
        prune(REVEAL_UNTIL, now);
    }

    private static boolean computeWardenView() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return false;
        if (mc.player.isSpectator()) return false;
        // 3.3.4：仅对局进行中生效——局末/大厅可能残留上一局的角色缓存，
        // 若不设门，本地「前监守者」会继续隐藏其他玩家（对方本地渲染不受影响）。
        if (RoleClient.game() == null || !RoleClient.game().isRunning()) return false;
        SRERole role = RoleClient.getCachedPlayerRole();
        return role != null && WardenConstants.ROLE_ID.equals(role.identifier());
    }

    /** 渲染热路径：读取 tick 缓存的判定。 */
    public static boolean isWardenView() {
        return wardenView;
    }

    public static long now() {
        Minecraft mc = Minecraft.getInstance();
        return mc.level == null ? 0L : mc.level.getGameTime();
    }

    public static void onPayload(WardenSoundPayload payload) {
        if (payload == null) return;
        long now = now();
        SMALL_UNTIL.clear();
        REVEAL_UNTIL.clear();
        // 圆圈生命周期 2s、生成间隔 1s：服务端快照只带每个目标最新的一条，
        // 上一条仍在显示中，必须保留到它自己的 endTick，否则会提前消失。
        Map<Integer, RippleView> next = new HashMap<>(RIPPLES);
        next.values().removeIf(view -> view.endTick() <= now);
        for (WardenSoundPayload.Entry entry : payload.entries()) {
            if (entry.smallTicks() > 0) SMALL_UNTIL.put(entry.player(), now + entry.smallTicks());
            if (entry.revealTicks() > 0) REVEAL_UNTIL.put(entry.player(), now + entry.revealTicks());
            if (entry.rippleTicks() > 0 && entry.rippleId() != 0) {
                // 同一个圆圈在多次快照里复用首次到期时间：不因每 4t 重发而把生命周期越推越长。
                RippleView old = next.get(entry.rippleId());
                long endTick = old != null ? old.endTick() : now + entry.rippleTicks();
                next.put(entry.rippleId(), new RippleView(entry.player(),
                        entry.rippleX(), entry.rippleY(), entry.rippleZ(), endTick));
            }
        }
        RIPPLES.clear();
        RIPPLES.putAll(next);
        rippleSnapshotDirty = true;
    }

    private static void prune(Map<UUID, Long> map, long now) {
        if (map.isEmpty()) return;
        map.values().removeIf(until -> until <= now);
    }

    /** Connection and round boundaries also reset the veil on players outside the Warden role. */
    public static void resetSession() {
        wardenView = false;
        veilActive = false;
        WardenVoiceClientState.update(false, null);
        clearAll();
    }

    public static void clearAll() {
        RIPPLES.clear();
        rippleSnapshotDirty = true;
        SMALL_UNTIL.clear();
        REVEAL_UNTIL.clear();
    }

    // ---- 判定 ----

    public static boolean isSelf(Player player) {
        Player self = Minecraft.getInstance().player;
        return self != null && self == player;
    }

    /** 杀手阵营（含杀手中立）：监守者的「队友」。迷失杀手按平民处理（看不见、不共享队友视野）。 */
    public static boolean isKillerTeam(UUID uuid) {
        try {
            if (uuid == null || RoleClient.game() == null) return false;
            if (WardenConstants.isLostKiller(RoleClient.game().getRole(uuid))) return false;
            return RoleClient.game().isKillerTeam(uuid);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isRevealed(UUID uuid) {
        Long until = uuid == null ? null : REVEAL_UNTIL.get(uuid);
        return until != null && until > now();
    }

    public static boolean isSmallSource(UUID uuid) {
        Long until = uuid == null ? null : SMALL_UNTIL.get(uuid);
        return until != null && until > now();
    }

    /** 当前活跃圆圈（快照；渲染线程安全遍历）。3.4.47 起只在内容变化时重建。 */
    public static List<RippleView> ripples() {
        if (rippleSnapshotDirty) {
            rippleSnapshot = List.copyOf(RIPPLES.values());
            rippleSnapshotDirty = false;
        }
        return rippleSnapshot;
    }

    /** 完全消失：本地是监守者、目标不是自己/队友/已显形。 */
    public static boolean isHiddenPlayer(AbstractClientPlayer player) {
        if (!wardenView || player == null) return false;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || player == mc.player) return false;
        if (!player.isAlive() || player.isSpectator()) return false;
        if (isKillerTeam(player.getUUID())) return false;
        return !isRevealed(player.getUUID());
    }

    /**
     * 小范围轮廓：被完全隐藏（未显形）且在小范围听距内发过声。
     * 身体仍不可见，只由原版 getRenderType 返回 RenderType.outline 画轮廓。
     */
    public static boolean shouldSmallOutline(AbstractClientPlayer player) {
        if (!wardenView || player == null) return false;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || player == mc.player) return false;
        if (!player.isAlive() || player.isSpectator()) return false;
        if (isKillerTeam(player.getUUID())) return false;
        return isHiddenPlayer(player) && isSmallSource(player.getUUID());
    }

    /**
     * 技能显形后的自动发光（用户 2026-10-19）：身体正常渲染的同时再画一圈轮廓。
     *
     * <p>由 {@code PlayerDimensionsAndRenderApi.GLOW_PLAYER} 让 {@code shouldEntityAppearGlowing} 返回 true；
     * 身体可见时原版用 {@code OutlineBufferSource} 渲染，玩家模型的
     * {@code entityTranslucent} 渲染类型自带 outline 变体，于是身体与轮廓同帧画出。
     */
    public static boolean shouldBodyGlow(AbstractClientPlayer player) {
        if (!wardenView || player == null) return false;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || player == mc.player) return false;
        if (!player.isAlive() || player.isSpectator()) return false;
        if (isKillerTeam(player.getUUID())) return false;
        return isRevealed(player.getUUID());
    }

    // ---- 尖啸体 ----

    public static boolean isWardenShrieker(Entity entity) {
        if (entity == null) return false;
        net.minecraft.network.chat.Component customName = entity.getCustomName();
        return customName != null && customName.getString().startsWith(WardenConstants.SHRIEKER_MARKER_PREFIX);
    }

    /** 尖啸体只属于放置它的监守者（标记后缀 = owner UUID）。 */
    public static boolean isOwnShrieker(Entity entity) {
        if (!isWardenShrieker(entity)) return false;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return false;
        String name = entity.getCustomName() == null ? "" : entity.getCustomName().getString();
        return io.wifi.starrailexpress.contract.client.RoleViewEvents.ownsDisplay(
                WardenConstants.SHRIEKER_MARKER, name, mc.player.getStringUUID());
    }

    // ---- 深暗之幕 ----

    /** 接收服务端的全黑状态（{@link com.cowboymod.warden.network.WardenVeilPayload}）。 */
    public static void setVeilActive(boolean active) {
        veilActive = active;
    }

    /**
     * 当前是否处于深暗之域全黑阶段。
     *
     * <p>3.4.46：改由服务端 payload 驱动（无物品、不占头盔栏）。决斗中的玩家服务端
     * 永远下发 false，因此决斗双方看不到全黑。
     */
    public static boolean isVeilActive() {
        return veilActive;
    }
}
