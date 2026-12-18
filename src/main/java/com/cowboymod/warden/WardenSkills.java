package com.cowboymod.warden;

import io.wifi.starrailexpress.contract.economy.EconomyEvents.LedgerCategory;

import io.wifi.starrailexpress.api.RoleSkill;
import io.wifi.starrailexpress.cca.SREPlayerShopComponent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.phys.Vec3;
import org.agmas.noellesroles.init.ModEffects;

import java.util.ArrayList;
import java.util.List;

/**
 * 监守者三个主动技能（顺序 = 切换顺序）：
 * 0 深暗回响（5s CD，扣 5 金币，释放瞬间以自身为中心向外扩散搜索全场，命中显形 3s）
 * 1 音波尖啸（120s CD，前方 5 格扇形击飞 + 缓慢 II + 显形 20s + 破法 20s）
 * 2 尖啸共鸣（90s CD，无尖啸体时提示且不进 CD）
 *
 * 第 4 个定义是隐藏的「切换技能」：shifted + modeSwitch，
 * 蹲下 + 技能键由 SRE 统一输入管线选中它，再把选中槽位循环到下一个真技能。
 * 这与药剂师/小偷的 toggle_mode 定义完全同款。
 *
 * handler 返回 false = 不进冷却、不播报；返回 true = 走 SRE 统一冷却/播报管线。
 */
public final class WardenSkills {
    private WardenSkills() {}

    public static final RoleSkill.Definition DEEP_DARK_ECHO = RoleSkill.skill(
                    WardenConstants.SKILL_ECHO_ID,
                    "skill.western_cowboy.warden.deep_dark_echo",
                    WardenSkills::deepDarkEcho)
            .cooldownTicks(100)
            .shifted(false)
            .showOnHud(false)
            .noAnnouncement()
            .build();

    public static final RoleSkill.Definition SONIC_SCREECH = RoleSkill.skill(
                    WardenConstants.SKILL_SCREECH_ID,
                    "skill.western_cowboy.warden.sonic_screech",
                    WardenSkills::sonicScreech)
            .cooldownTicks(2400)
            .shifted(false)
            .showOnHud(false)
            .noAnnouncement()
            .build();

    public static final RoleSkill.Definition SHRIEK_RESONANCE = RoleSkill.skill(
                    WardenConstants.SKILL_RESONANCE_ID,
                    "skill.western_cowboy.warden.shriek_resonance",
                    WardenSkills::shriekResonance)
            .cooldownTicks(1800)
            .shifted(false)
            .showOnHud(false)
            .noAnnouncement()
            .build();

    /** 隐藏切换定义：蹲下 + 技能键循环三个真技能（药剂师同款 modeSwitch）。 */
    public static final RoleSkill.Definition SWITCH_SKILL = RoleSkill.skill(
                    WardenConstants.SKILL_SWITCH_ID,
                    "skill.western_cowboy.warden.switch_skill",
                    ctx -> RoleSkill.selectSkill(ctx.player(), ctx.abilityCCA().getSelectedSkill() + 1))
            .shifted(true)
            .modeSwitch(true)
            .announceToSelf(false)
            .showOnHud(false)
            .build();

    /** 仅用于保证类初始化（技能定义在类加载时创建）。 */
    public static void register() {
    }

    // ---- 技能 1：深暗回响 ----

    private static boolean deepDarkEcho(RoleSkill.RoleSkillContext ctx) {
        ServerPlayer player = ctx.player();
        if (!WardenRuntime.isWarden(player)) return false;

        SREPlayerShopComponent shop = SREPlayerShopComponent.KEY.get(player);
        if (shop.balance < WardenConstants.ECHO_COST) {
            player.displayClientMessage(Component.translatable("message.western_cowboy.warden.no_coin"), true);
            return false;
        }
        shop.replaceBalance(shop.balance - WardenConstants.ECHO_COST, LedgerCategory.MODIFIER_EFFECT);

        WardenPlayerComponent comp = WardenPlayerComponent.get(player);
        // 3.4.43：施放瞬间对全场同维度目标做快照排队，波前以 2 格/tick（40 格/s）向外推进。
        Vec3 center = player.getEyePosition();
        long now = player.level().getGameTime();
        List<WardenPlayerComponent.EchoCheck> checks = new ArrayList<>();
        for (ServerPlayer target : player.serverLevel().players()) {
            if (target == player || target.isSpectator() || !target.isAlive()) continue;
            double distance = target.getEyePosition().distanceTo(center);
            long due = now + (long) Math.ceil(distance / WardenConstants.ECHO_SCAN_BLOCKS_PER_TICK);
            checks.add(new WardenPlayerComponent.EchoCheck(target.getUUID(), due,
                    due - WardenConstants.ECHO_SOUND_WINDOW_TICKS, false));
        }
        comp.queueEchoScan(center, now, checks);
        player.level().playSound(null, player.blockPosition(), SoundEvents.WARDEN_LISTENING, SoundSource.PLAYERS, 1.0F, 1.0F);
        return true;
    }

    // ---- 技能 2：音波尖啸 ----

    private static boolean sonicScreech(RoleSkill.RoleSkillContext ctx) {
        ServerPlayer player = ctx.player();
        if (!WardenRuntime.isWarden(player)) return false;

        ServerLevel level = player.serverLevel();
        Vec3 look = player.getLookAngle();
        Vec3 flat = new Vec3(look.x, 0.0D, look.z);
        Vec3 forward = flat.lengthSqr() < 1.0E-4D ? new Vec3(0.0D, 0.0D, 1.0D) : flat.normalize();

        WardenPlayerComponent comp = WardenPlayerComponent.get(player);
        // 3.4.9：扇形范围与当前小范围听距相同（随耳朵升级增长，初始 6 格）
        double range = comp.smallRadius();
        boolean revealedAny = false;

        for (ServerPlayer target : level.players()) {
            if (target == player || target.isSpectator() || !target.isAlive()) continue;
            Vec3 delta = new Vec3(target.getX() - player.getX(), 0.0D, target.getZ() - player.getZ());
            double distance = delta.length();
            if (distance > range) continue;
            Vec3 direction = distance < 1.0E-4D ? forward : delta.normalize();
            if (direction.dot(forward) < WardenConstants.SCREECH_MIN_DOT) continue;

            // 击飞（队友也会被击飞，用户 2026-10-18 口径）
            target.setDeltaMovement(direction.x * 1.4D, 0.42D, direction.z * 1.4D);
            target.hurtMarked = true;
            target.connection.send(new ClientboundSetEntityMotionPacket(target));

            target.addEffect(new MobEffectInstance(
                    MobEffects.MOVEMENT_SLOWDOWN, WardenConstants.SCREECH_SLOW_TICKS, 1, false, true, true));
            target.addEffect(new MobEffectInstance(
                    ModEffects.SKILL_BANED, WardenConstants.SCREECH_SPELLBREAK_TICKS, 0, false, true, true));
            target.addEffect(new MobEffectInstance(
                    ModEffects.INVENTORY_BANED, WardenConstants.SCREECH_SPELLBREAK_TICKS, 0, false, true, true));

            comp.reveal(target.getUUID(), WardenConstants.SCREECH_REVEAL_TICKS);
            revealedAny = true;
        }

        if (revealedAny) comp.sync();
        level.playSound(null, player.blockPosition(), SoundEvents.WARDEN_SONIC_BOOM, SoundSource.PLAYERS, 1.5F, 1.0F);
        return true;
    }

    // ---- 技能 3：尖啸共鸣 ----

    private static boolean shriekResonance(RoleSkill.RoleSkillContext ctx) {
        ServerPlayer player = ctx.player();
        if (!WardenRuntime.isWarden(player)) return false;
        return WardenResonanceService.start(player);
    }
}
