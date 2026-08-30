package com.cowboymod.actor;

import com.cowboymod.CowboyMod;
import io.wifi.starrailexpress.api.CustomWinnerRole;
import io.wifi.starrailexpress.game.GameUtils.WinStatus;
import io.wifi.starrailexpress.util.ShopEntry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * 「影帝」：独赢中立（紫色）。对演员的反制角色——有演员的对局中 4% 概率生成，并被演员直接绑定为观众。
 * 影帝无法被任何人伤害（死亡全部拦截），只有演员能「攻击」他。影帝天然无武器（中立无法捡枪，商店为空），
 * 唯一攻击手段是谢幕时刻发放的小刀与左轮。
 *
 * 影帝唯一获胜途径 = 谢幕时刻（存活只剩演员+影帝）被演员亲手击杀：
 * - 演员击杀影帝 → 影帝获胜，且影帝不死（存活获胜结束，allowDeath 拦截直接宣布）
 * - 有影帝的谢幕时刻中，影帝意外死亡（自杀/环境/掉线判死）→ 演员获胜
 * - 有影帝的谢幕时刻中，演员死亡（任何方式，含被影帝亲手击杀）→ 演员获胜
 *
 * 谢幕前影帝死亡 → 演员变「失忆患者」继续游戏（不再是演员）。
 * 胜负由 ActorHandler 宣布（allowDeath 直接宣布 / audienceFactionWin / onAllowGameEnd；本类 checkWin 不返回 CUSTOM）。
 */
public class EmperorRole extends CustomWinnerRole {
    public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "yidi");
    public static final int COLOR = 0xFF9C27B0; // 紫色（演员棕色 0xFFB8860B 不改）

    public EmperorRole() {
        super(ID, COLOR, false, false, MoodType.FAKE, Integer.MAX_VALUE, true);
        setNeutrals(true).setNeutralForKiller(false)   // 独赢中立（同演员）：不阻断平民提前胜利
            .setCanIgnoreBlackout(true)                // 黑暗/聚光灯演出环境无影响
            .setCanSeeCoin(true)
            .setCanPickUpRevolver(false)               // 双保险：中立本就无法捡拾武器（地面拾取被拦；谢幕发放走 insertStackInFreeSlot 不受影响）
            .setEnvironmentalImmunity(true)            // 环境死亡免疫（配合 allowDeath 兜底）
            .setFallDamageImmune(true)
            .setDarknessImmune(true)
            .setCanBePoisoned(false)                   // 不可中毒死亡
            .setDefaultMax(0).setDefaultEnableChance(0).setDefaultEnableNeededPlayerCount(0)  // 防随机自刷（影帝只由演员在场时 4% 概率生成）
            .setCanBeRandomedByOtherRoles(false);
    }

    @Override
    public WinStatus checkWin(ServerPlayer player, WinStatus winStatus) {
        // 结算判定每 tick 都会经过这里（CustomWinnerClass 只对存活的 CustomWinnerRole 调用）。
        // 兜底触发谢幕（与 ActorRole.checkWin 相同）；影帝不阻断结算、不自行宣布获胜——
        // 影帝/演员的胜负统一由 ActorHandler.onAllowGameEnd 的 finaleCompleted 分支宣布。
        ActorHandler.maybeStartFinale(player.serverLevel());
        return WinStatus.NOT_MODIFY;
    }

    /**
     * 影帝不可死：角色级拦截先于 AllowPlayerDeathWithKiller 事件执行（GameMode 死亡流水线），
     * 若这里无条件 return false 会把死亡短路掉，谢幕击杀事件永远不会触发。
     * 因此 killer 是真实演员 → return true 放行到事件层，由 ActorHandler.allowDeath 处理
     * （影帝获胜且不死、演员不受反噬）；其余（自杀/环境/其他玩家）→ 一律不死。
     */
    @Override
    public boolean allowDeath(Player victim, @Nullable Player killer, ResourceLocation deathReason, boolean spawnBody) {
        if (killer != null && ActorHandler.isActor(killer)) {
            return true; // 交给 ActorHandler.allowDeath（巫毒反噬）
        }
        return false;
    }

    /** 影帝没有商店（空列表 ≠ null：null 且 canUseKiller 才会兜底默认小刀条目） */
    @Override
    public List<ShopEntry> getShopEntries() {
        return List.of();
    }

    /** 影帝天然无武器（无初始物品；谢幕时刻才由系统发放小刀+左轮） */
    @Override
    public List<ItemStack> getDefaultItems() {
        return List.of();
    }

    // 无需 serverGameTickEvent：绑定/谢幕/HUD 全部由演员的 tick（ActorRole → ActorHandler.tick）驱动；
    // 无需 win()：checkWin 永不返回 CUSTOM，胜负走 ActorHandler.onAllowGameEnd。
}
