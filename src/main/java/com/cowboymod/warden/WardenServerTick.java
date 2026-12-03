package com.cowboymod.warden;

import com.cowboymod.WesternCowboyComponent;
import com.cowboymod.warden.network.WardenSoundPayload;
import com.cowboymod.warden.voice.WardenVoiceState;
import io.wifi.starrailexpress.cca.SREGameWorldComponent;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;

/**
 * 监守者服务端主循环（方案 §7.1，由 {@link WardenServerInit} 统一调用）。
 *
 * 每 tick：
 * - 深暗回响待扫描到期结算（全场隔墙扫描）；
 * - 共鸣演出到期结束；
 * - 事件化声音圆圈（{@link WardenRippleService}：发声瞬间生成、原地 1s 无动画显示）；
 * - 刷新监守者语音听距快照（{@link WardenVoiceState}，供 SVC 线程读取）。
 * 每 20t：
 * - 本体愤怒结算（收益/衰减/档位）；
 * - 尖啸体愤怒充能。
 * 每 4t：
 * - 下发声音圆圈/轮廓/显形快照（仅给监守者）。
 */
public final class WardenServerTick {
    private WardenServerTick() {}

    public static void tick(MinecraftServer server) {
        long now = server.overworld() == null ? 0L : server.overworld().getGameTime();
        WardenVoiceState.tick(server);
        // 愤怒 ≥600 专属音乐：只做状态切换判定，变化时才广播
        WardenMusicService.tick(server);

        for (ServerPlayer warden : server.getPlayerList().getPlayers()) {
            // 3.4.42：SRE 死亡=切旁观者（血量不变、isAlive 仍为 true），必须显式排除旁观者，
            // 否则死亡后的监守者仍会继续结算愤怒/收集声音。
            if (!WardenRuntime.isPlayingWarden(warden)) continue;
            WardenPlayerComponent comp = WardenPlayerComponent.get(warden);

            if (comp.getRosterSize() <= 0) {
                SREGameWorldComponent game = SREGameWorldComponent.KEY.maybeGet(warden.serverLevel()).orElse(null);
                int starting = game == null ? 0 : game.getStartingPlayerCount();
                comp.setRosterSize(starting > 0 ? starting : Math.max(1, server.getPlayerList().getPlayerCount()));
            }

            if (now % 20L == 0L) {
                WardenAngerService.settle(warden);
                WardenShriekerService.accrueAnger(warden, comp);
            }

            // 3.4.27 开锁器专属皮肤：给监守者背包里的开锁器打数据组件（每 0.25s 补标）。
            // 组件随物品栈同步，所以其他人看到的也是 sculk 皮肤；别人的开锁器不带组件。
            if (now % 5L == 0L) {
                WardenItems.markLockpicks(warden);
            }

            // 3.4.43 尖啸体共享视野：每 tick 只查一次尖啸体中心，ripple 与 payload 共用。
            Vec3 shriekerCenter = WardenShriekerService.center(warden.serverLevel(), comp);

            processEchoScans(warden, comp, now);
            WardenRippleService.tick(warden, comp, now, shriekerCenter);

            if (comp.isResonating() && now >= comp.getResonanceEndTick()) {
                WardenResonanceService.finish(warden);
            }

            if (now % 4L == 0L) {
                sendSoundPayload(warden, comp, now, shriekerCenter);
            }
        }
    }

    /**
     * 深暗回响结算（3.4.43 重做）：施放瞬间已按波前到达时间入队，每 tick 只处理到期的检查。
     *
     * <p>判定（用户 2026-10-22）：
     * <ul>
     *   <li>从施放点直接看得见目标当前眼睛位置 → 立即显形 3s；</li>
     *   <li>有掩体遮挡 → 波前到达前 0.5s 内发过声音 → 显形；否则补一轮「到达后 0.5s」；</li>
     *   <li>两轮都没有声音 → 不显形。</li>
     * </ul>
     * 视线用 {@link ServerLevel#clip} 而不是 {@code hasLineOfSight}：原版在 128 格外直接返回 false。
     */
    private static void processEchoScans(ServerPlayer warden, WardenPlayerComponent comp, long now) {
        List<WardenPlayerComponent.EchoScan> scans = comp.echoScans();
        if (scans.isEmpty()) return;

        ServerLevel level = warden.serverLevel();
        boolean revealedAny = false;

        Iterator<WardenPlayerComponent.EchoScan> scanIterator = scans.iterator();
        while (scanIterator.hasNext()) {
            WardenPlayerComponent.EchoScan scan = scanIterator.next();

            // 第二轮检查先攒在本地，等迭代结束再并入 pending（边迭代边 add 会 CME）。
            List<WardenPlayerComponent.EchoCheck> secondRound = new ArrayList<>();
            Iterator<WardenPlayerComponent.EchoCheck> checkIterator = scan.pending.iterator();
            while (checkIterator.hasNext()) {
                WardenPlayerComponent.EchoCheck check = checkIterator.next();
                if (check.dueTick() > now) continue;
                checkIterator.remove();

                if (!(level.getPlayerByUUID(check.target()) instanceof ServerPlayer target)) continue;
                if (target.isSpectator() || !target.isAlive()) continue;

                boolean seen = hasClearLine(level, warden, scan.center, target);
                if (!seen) {
                    long lastSound = WardenSoundLedger.lastActiveTick(check.target(), now);
                    seen = lastSound >= check.earliestSoundTick();
                    if (!seen && !check.secondRound()) {
                        // 第一轮没听到：补一轮「波前到达后 0.5s」窗口。
                        secondRound.add(new WardenPlayerComponent.EchoCheck(check.target(),
                                check.dueTick() + WardenConstants.ECHO_SOUND_WINDOW_TICKS,
                                check.dueTick(), true));
                    }
                }

                if (seen) {
                    comp.reveal(check.target(), WardenConstants.ECHO_REVEAL_TICKS);
                    scan.revealed++;
                    revealedAny = true;
                }
            }
            scan.pending.addAll(secondRound);

            if (scan.pending.isEmpty()
                    || now - scan.startTick > WardenConstants.ECHO_SCAN_MAX_TICKS) {
                // 每次扫描最多一次「闻声」提示（用来告诉监守者这次扫到了东西）。
                if (scan.revealed > 0 && !scan.sniffed) {
                    scan.sniffed = true;
                    level.playSound(null, warden.blockPosition(), SoundEvents.WARDEN_SNIFF,
                            SoundSource.PLAYERS, 1.0F, 1.0F);
                }
                scanIterator.remove();
            }
        }

        if (revealedAny) comp.sync();
    }

    /** 从施放点到目标眼睛是否有掩体遮挡（无距离上限）。 */
    private static boolean hasClearLine(ServerLevel level, ServerPlayer warden, Vec3 from,
                                        ServerPlayer target) {
        BlockHitResult hit = level.clip(new ClipContext(from, target.getEyePosition(),
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, warden));
        return hit.getType() == HitResult.Type.MISS;
    }

    /**
     * 正在与监守者决斗的牛仔（倒计时/战斗中），没有则 null。
     *
     * <p>3.4.46（用户 2026-10-23）：监守者被拉进牛仔对决后，必须在自己的视野里
     * <b>只在对决期间</b>看见对手——监守者平时对所有非队友隐身，决斗场里两人相距约 10 格，
     * 不给显形就等于蒙眼对枪。
     */
    private static UUID duelOpponent(ServerPlayer warden) {
        for (WesternCowboyComponent comp : WesternCowboyComponent.getAllActive()) {
            WesternCowboyComponent.DuelState state = comp.getDuelState();
            if (state != WesternCowboyComponent.DuelState.COUNTDOWN
                    && state != WesternCowboyComponent.DuelState.FIGHTING) continue;
            if (warden.getUUID().equals(comp.getDuelTargetUuid())) return comp.getPlayerUuid();
        }
        return null;
    }

    /** 决斗期间强制显形的刷新时长：payload 每 4t 一次，留 8t 余量避免两包之间闪没。 */
    private static final int DUEL_REVEAL_TICKS = 8;

    /** 下发声音圆圈 / 小范围轮廓 / 显形快照（仅给监守者本人）。 */
    private static void sendSoundPayload(ServerPlayer warden, WardenPlayerComponent comp, long now,
                                         Vec3 shriekerCenter) {
        ServerLevel level = warden.serverLevel();
        double smallRadius = comp.smallRadius();
        Vec3 ear = WardenConstants.chest(warden);
        UUID duelOpponentId = duelOpponent(warden);

        List<WardenSoundPayload.Entry> entries = new ArrayList<>();
        for (ServerPlayer target : level.players()) {
            if (target == warden || target.isSpectator() || !target.isAlive()) continue;
            long last = WardenSoundLedger.lastActiveTick(target.getUUID(), now);
            long smallUntil = last + WardenConstants.SMALL_OUTLINE_TICKS;
            // 3.4.43 尖啸体共享视野：离监守者或尖啸体任一中心更近都算数。
            Vec3 chest = WardenConstants.chest(target);
            double dWarden = chest.distanceTo(ear);
            double dShrieker = shriekerCenter == null ? Double.MAX_VALUE : chest.distanceTo(shriekerCenter);
            double distance = Math.min(dWarden, dShrieker);

            int smallTicks = last >= 0L && now <= smallUntil && distance <= smallRadius
                    ? (int) Math.max(0L, smallUntil - now) : 0;
            int revealTicks = (int) Math.min(Integer.MAX_VALUE, comp.revealRemaining(target.getUUID()));
            // 3.4.46：决斗对手在决斗期间对监守者显形（身体 + 轮廓）。
            // 只在 duelState=COUNTDOWN/FIGHTING 时生效，对决一结束下一包就恢复隐身。
            if (target.getUUID().equals(duelOpponentId)) {
                revealTicks = Math.max(revealTicks, DUEL_REVEAL_TICKS);
            }

            WardenRippleService.Ripple ripple = WardenRippleService.rippleOf(warden, target.getUUID());
            int rippleId = 0;
            int rippleTicks = 0;
            double rx = 0.0D;
            double ry = 0.0D;
            double rz = 0.0D;
            if (ripple != null && ripple.until() > now) {
                rippleId = ripple.id();
                rippleTicks = (int) Math.max(0L, ripple.until() - now);
                rx = ripple.x();
                ry = ripple.y();
                rz = ripple.z();
            }

            if (smallTicks > 0 || revealTicks > 0 || rippleTicks > 0) {
                entries.add(new WardenSoundPayload.Entry(target.getUUID(),
                        smallTicks, revealTicks, rippleId, rippleTicks, rx, ry, rz));
            }
        }
        ServerPlayNetworking.send(warden, new WardenSoundPayload(List.copyOf(entries)));
    }
}
