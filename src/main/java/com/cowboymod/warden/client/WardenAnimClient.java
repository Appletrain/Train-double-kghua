package com.cowboymod.warden.client;

import com.cowboymod.warden.network.WardenAnimPayload;
import com.cowboymod.warden.WardenConstants;
import io.wifi.starrailexpress.contract.client.ClientCameraCutRegistry;
import com.kghua.npcai.data.NpcModelData;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 监守者动画客户端状态（3.4.17）。
 *
 * <ul>
 *   <li>出场：服务端广播 kind=0/3，客户端记录「收到包时的本地 gameTime」为起点；
 *       所有收到包的人（全场版=同维度所有人，私人版=所有同维度玩家也会收到，用于渲染
 *       附近的模型）在 <b>155t</b>（6.708s 动画 + 片头 1s 冻结）内原版玩家<b>整个
 *       renderer 被 HEAD 取消</b>（身体/图层/手持物/名字牌全部不画），由
 *       {@code WardenAnimRenderer} 用烘焙模型 {@code npc_emerge_girl.txt}
 *       （监守者娘 2.0 的 {@code extra2}）绘制。</li>
 *   <li>攻击：服务端在 CD 通过后广播 kind=2；两臂只套用模型 rot.x（用户口径），
 *       y/z 置 0，袖子同步；身体/腿/手持物走原版。</li>
 *   <li>镜头（2026-10-20 最新口径，两档相同）：缓慢推轨。起点 = 落点正前方 3 格、
 *       高 1.0 格；终点 = 正前方 5 格、高 1.5 格；全程平视（pitch=0），
 *       朝向 = 出场 bodyYaw + 180°，不随玩家转头/晃动改变。
 *       <b>≥300 全场版</b>同维度所有玩家都锁这个机位并观看（3.4.23 修正）；
 *       <b>&lt;300 私人版</b>只有监守者本人锁这个机位，其他玩家不切镜头、不被硬控，
 *       附近的玩家用自己的普通视角能看到同一段出场模型。</li>
 * </ul>
 *
 * 时间基准全部用本地 gameTime（收到包的时刻），避免服务端/客户端 tick 偏差。
 * 状态按 UUID 存（实体 id 在客户端可能尚未生成/跨维度）。
 */
public final class WardenAnimClient {
    public static final ResourceLocation RESONANCE = ResourceLocation.fromNamespaceAndPath(
            WardenConstants.MOD_ID, "warden_resonance_cut");

    private WardenAnimClient() {}

    /**
     * 出场硬控/动画窗口（tick）：extra2 原长 161/24 s = 6.7083s，片头再冻结 1s
     * （用户 2026-10-20：整段动画前面加 1s 不播放动画的时间，出土更慢，镜头仍缓慢移动），
     * 合计 7.7083s，向上取整 <b>155t</b>。
     */
    public static final int EMERGE_TICKS = 155;
    /** 片头冻结时长：模型停在 t=0（双手仍在地底、身体不可见），镜头照常推轨。 */
    public static final float EMERGE_FREEZE_SECONDS = 1.0F;
    /** 烘焙模型本体长度（不含片头 1s 冻结）。 */
    public static final float EMERGE_SECONDS = 161F / 24F;
    /** 攻击动画 0.54167s ≈ 11 tick；多留 1t 防止尾帧被提前裁掉。 */
    public static final int ATTACK_TICKS = 12;

    private static final ResourceLocation ATTACK =
            ResourceLocation.fromNamespaceAndPath("western_cowboy", "npc_attack.txt");

    private static final Map<UUID, Long> EMERGE_START = new HashMap<>();
    /** 每个出场主体的服务端落点（所有客户端共用，用于抵消传送包迟到）。 */
    private static final Map<UUID, Vec3> EMERGE_ANCHOR = new HashMap<>();
    /** 出场瞬间锁定的身体朝向（度）：模型与镜头都用它，不跟随玩家实际转头。 */
    private static final Map<UUID, Float> EMERGE_YAW = new HashMap<>();
    private static final Map<UUID, Long> ATTACK_START = new HashMap<>();

    /** 当前过场镜头的主体（监守者 UUID）；所有客户端一致，不要求本地玩家是监守者。 */
    private static UUID localEmergeId;
    private static long localEmergeStart;
    private static long localEmergeEnd;
    /** 共鸣传送落点（尖啸体底座，脚底中心）；由服务端随包下发，所有客户端一致。 */
    private static Vec3 localAnchor;
    /** 出场瞬间的身体朝向（度）；镜头方向/起点据此固定，不随动画头部转动。 */
    private static float localBodyYaw;
    private static boolean cameraForced;
    private static CameraType savedCameraType;
    private static ClientLevel lastLevel;

    // ────────────────────────── 生命周期 ──────────────────────────

    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != lastLevel) {
            clearAll();
            // 回到主菜单/断开连接：音乐立即停；切维度/重进由服务端 JOIN 补发
            if (mc.level == null) WardenMusicClient.stop();
            lastLevel = mc.level;
        }
        if (mc.level == null) return;
        long now = WardenClient.now();
        prune(EMERGE_START, now, EMERGE_TICKS);
        prune(ATTACK_START, now, ATTACK_TICKS);
        if (localEmergeEnd > 0L) {
            if (now >= localEmergeEnd || mc.player == null || !mc.player.isAlive()) {
                endLocal();
            } else if (!ClientCameraCutRegistry.enabled(WardenConstants.ROLE_ID, RESONANCE)) {
                restoreCamera();
            } else if (cameraForced && mc.options.getCameraType() != CameraType.THIRD_PERSON_BACK) {
                // 过场期间玩家按 F5 也拉回第三人称（固定镜头挂在第三人称相机上）
                mc.options.setCameraType(CameraType.THIRD_PERSON_BACK);
            }
        }
    }

    public static void onPayload(WardenAnimPayload payload) {
        if (payload == null) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        long now = WardenClient.now();
        UUID id = payload.playerId();
        switch (payload.kind()) {
            case WardenAnimPayload.KIND_RESONANCE_START -> {
                EMERGE_START.put(id, now);
                EMERGE_ANCHOR.put(id, new Vec3(payload.anchorX(), payload.anchorY(), payload.anchorZ()));
                EMERGE_YAW.put(id, payload.bodyYaw());
                // ≥300 全场版（3.4.23 用户口径）：同维度所有玩家都锁到同一条固定机位观看，
                // 整段 155t 硬控。之前的实现只给监守者本人锁镜头，其他人只吃 MOVE_BANED 等
                // 硬控却留在原地视角，看不到远处的出场动画。
                if (mc.player != null && mc.player.isAlive()) {
                    beginLocal(payload, now);
                }
            }
            case WardenAnimPayload.KIND_RESONANCE_START_PRIVATE -> {
                EMERGE_START.put(id, now);
                EMERGE_ANCHOR.put(id, new Vec3(payload.anchorX(), payload.anchorY(), payload.anchorZ()));
                EMERGE_YAW.put(id, payload.bodyYaw());
                // <300 私人版：只有监守者本人锁固定镜头/清界面；其他玩家不切镜头、不被硬控，
                // 只把出场模型渲染出来（附近的人用自己的普通视角就能看到）。
                if (mc.player != null && mc.player.isAlive() && id.equals(mc.player.getUUID())) {
                    beginLocal(payload, now);
                }
            }
            case WardenAnimPayload.KIND_RESONANCE_STOP -> {
                EMERGE_START.remove(id);
                EMERGE_ANCHOR.remove(id);
                EMERGE_YAW.remove(id);
                if (id.equals(localEmergeId)) endLocal();
            }
            case WardenAnimPayload.KIND_ATTACK -> {
                ATTACK_START.put(id, now);
                // 3.4.29：特殊形态的手臂不再抬手，改由悬浮拳插播「上勾拳」。
                WardenFistClient.onAttack(id);
            }
            case WardenAnimPayload.KIND_MUSIC_START -> WardenMusicClient.start();
            case WardenAnimPayload.KIND_MUSIC_STOP -> WardenMusicClient.stop();
            default -> { }
        }
    }

    public static void clearAll() {
        EMERGE_START.clear();
        EMERGE_ANCHOR.clear();
        EMERGE_YAW.clear();
        ATTACK_START.clear();
        endLocal();
    }

    private static void prune(Map<UUID, Long> map, long now, int windowTicks) {
        if (map.isEmpty()) return;
        map.values().removeIf(start -> now - start >= windowTicks);
    }

    /**
     * 本地开始锁定镜头（3.4.8：只有监守者本人的客户端会走到这里）。
     * 落点/朝向直接取服务端下发的值，保证每次出场机位一致。
     */
    private static void beginLocal(WardenAnimPayload payload, long now) {
        localEmergeId = payload.playerId();
        localEmergeStart = now;
        localEmergeEnd = now + EMERGE_TICKS;
        localAnchor = new Vec3(payload.anchorX(), payload.anchorY(), payload.anchorZ());
        localBodyYaw = payload.bodyYaw();
        if (ClientCameraCutRegistry.enabled(WardenConstants.ROLE_ID, RESONANCE)) {
            forceCamera(CameraType.THIRD_PERSON_BACK);
        }
        // 硬控观看：关掉当前界面（背包/商店/聊天等），否则过场画面会被界面盖住。
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen != null) mc.setScreen(null);
    }

    /** 当前是否处于共鸣过场（供黑幕等其它全屏效果临时让位）。 */
    public static boolean isCinematicActive() {
        return localEmergeId != null && localEmergeEnd > 0L && WardenClient.now() < localEmergeEnd;
    }

    /**
     * 过场落点（仅当 playerId 是当前过场主体时返回）。
     *
     * <p>供渲染器抵消「实体传送包可能晚于动画开始包到达」：远程客户端在开头
     * 一两帧里实体可能还停在旧位置，渲染时把模型平移回服务端落点。
     */
    public static Vec3 emergeAnchor(UUID playerId) {
        if (playerId == null) return null;
        Long start = EMERGE_START.get(playerId);
        if (start == null || WardenClient.now() - start >= EMERGE_TICKS) return null;
        return EMERGE_ANCHOR.get(playerId);
    }

    /**
     * 出场瞬间锁定的身体朝向（度）；不在出场窗口返回 {@link Float#NaN}。
     * 渲染器用它固定模型朝向——玩家左右晃动/转头都不会改变。
     */
    public static float emergeYaw(UUID playerId) {
        if (playerId == null) return Float.NaN;
        Long start = EMERGE_START.get(playerId);
        if (start == null || WardenClient.now() - start >= EMERGE_TICKS) return Float.NaN;
        Float yaw = EMERGE_YAW.get(playerId);
        return yaw == null ? Float.NaN : yaw;
    }

    private static void endLocal() {
        localEmergeId = null;
        localEmergeStart = 0L;
        localEmergeEnd = 0L;
        localAnchor = null;
        localBodyYaw = 0F;
        restoreCamera();
    }

    // ────────────────────────── 出场 ──────────────────────────

    /** 是否处于出场窗口（本地 tick 判定；所有客户端都生效，包括非监守者）。 */
    public static boolean isEmerging(AbstractClientPlayer player) {
        if (player == null) return false;
        Long start = EMERGE_START.get(player.getUUID());
        return start != null && WardenClient.now() - start < EMERGE_TICKS;
    }

    /** 出场动画起点 tick（本地 gameTime）；不在出场窗口返回 −1。供原版监守者模型驱动。 */
    public static long emergeStart(AbstractClientPlayer player) {
        if (player == null) return -1L;
        Long start = EMERGE_START.get(player.getUUID());
        if (start == null || WardenClient.now() - start >= EMERGE_TICKS) return -1L;
        return start;
    }

    /** 出场动画时刻（秒，已扣除片头冻结）；不在出场窗口返回 −1。 */
    public static float emergeTime(AbstractClientPlayer player, float partialTick) {
        if (player == null) return -1F;
        Long start = EMERGE_START.get(player.getUUID());
        if (start == null) return -1F;
        float raw = (WardenClient.now() - start + partialTick) / 20F;
        if (raw < 0F) return -1F;
        // 3.4.21：片头 1s 冻结在模型第 0 帧（双手入土、身体不可见），之后按原速播放。
        float t = raw - EMERGE_FREEZE_SECONDS;
        return Math.min(Math.max(t, 0F), EMERGE_SECONDS);
    }

    // ────────────────────────── 攻击 ──────────────────────────

    /**
     * 攻击窗口内返回两臂的 Blockbench rot.x（度）；否则 null。
     * 攻击模型两臂关键帧一致：0@0 → 127.5@0.25s → 0@0.5s（catmullrom）。
     */
    public static Float attackArmDeg(AbstractClientPlayer player, float ageInTicks) {
        if (player == null) return null;
        Long start = ATTACK_START.get(player.getUUID());
        if (start == null) return null;
        NpcModelData.Model model = NpcModelData.get(ATTACK);
        if (model == null || model.bones().length == 0) return null;
        float partial = Mth.clamp(ageInTicks - player.tickCount, 0F, 1F);
        float t = (WardenClient.now() - start + partial) / 20F;
        if (t < 0F || t > (float) model.length()) return null;
        int bone = findBone(model, "Right_Arm");
        if (bone < 0) return null;
        NpcModelData.Track track = model.track(bone, NpcModelData.CHAN_ROT);
        if (track == null) return null;
        float[] rot = {0F, 0F, 0F};
        NpcModelData.sampleTrack(track, t, rot);
        return rot[0];
    }

    // ────────────────────────── 镜头 ──────────────────────────

    /**
     * 共鸣出场镜头（2026-10-20 最新口径，全场/私人两档完全相同）。
     *
     * <p><b>慢速推轨</b>：起点 = 落点正前方 <b>3 格</b>、脚底 <b>+1.0 格</b>；
     * 终点 = 正前方 <b>5 格</b>、脚底 <b>+1.5 格</b>；全程 <b>平视</b>（pitch=0）。
     * 水平朝向 = 出场 bodyYaw + 180°（正对模型），不跟玩家视线——模型与镜头都用
     * 服务端下发并锁定的 bodyYaw。{@code keepRotation=false} 让镜头控制器
     * 同时覆盖位置与朝向。
     */
    public static ClientCameraCutRegistry.Shot cameraShot(float partialTick) {
        if (!cameraForced) return null;
        if (localEmergeId == null || localEmergeEnd <= 0L) return null;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || !mc.player.isAlive()) return null;
        long now = WardenClient.now();
        if (now >= localEmergeEnd) return null;
        if (localAnchor == null) return null;

        // 整段窗口（含片头 1s 冻结，共 155t）smoothstep 推轨：3 格/+1.0 → 5 格/+1.5，始终平视。
        // 冻结那一秒里模型不动，但镜头照常缓慢前移（用户 3.4.21 口径）。
        float elapsed = (float) (now - localEmergeStart) + partialTick;
        float u = Mth.clamp(elapsed / EMERGE_TICKS, 0.0F, 1.0F);
        float eased = u * u * (3.0F - 2.0F * u);
        double dist = 3.0D + 2.0D * eased;
        double height = 1.0D + 0.5D * eased;

        double rad = Math.toRadians(localBodyYaw);
        // 实体前方(yaw) = (−sin, cos)。
        Vec3 camPos = new Vec3(
                localAnchor.x - Math.sin(rad) * dist,
                localAnchor.y + height,
                localAnchor.z + Math.cos(rad) * dist);
        float camYaw = Mth.wrapDegrees(localBodyYaw + 180.0F);
        return new ClientCameraCutRegistry.Shot(camPos, camYaw, 0.0F, false);
    }

    private static void forceCamera(CameraType type) {
        if (cameraForced) return;
        Minecraft mc = Minecraft.getInstance();
        savedCameraType = mc.options.getCameraType();
        mc.options.setCameraType(type);
        cameraForced = true;
    }

    private static void restoreCamera() {
        if (!cameraForced) return;
        Minecraft mc = Minecraft.getInstance();
        if (savedCameraType != null) mc.options.setCameraType(savedCameraType);
        cameraForced = false;
    }

    // ────────────────────────── 姿态数学 ──────────────────────────

    private static int findBone(NpcModelData.Model model, String name) {
        for (NpcModelData.Bone b : model.bones()) {
            if (name.equals(b.name())) return b.id();
        }
        return -1;
    }
}
