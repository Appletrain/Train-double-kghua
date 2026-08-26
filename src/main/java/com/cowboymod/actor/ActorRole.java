package com.cowboymod.actor;

import com.cowboymod.CowboyMod;
import com.cowboymod.actor.item.ActorItems;
import io.wifi.starrailexpress.api.CustomWinnerRole;
import io.wifi.starrailexpress.cca.SREGameWorldComponent;
import io.wifi.starrailexpress.game.GameConstants;
import io.wifi.starrailexpress.game.GameUtils.WinStatus;
import io.wifi.starrailexpress.game.ShopContent;
import io.wifi.starrailexpress.index.TMMItems;
import io.wifi.starrailexpress.util.ShopEntry;
import io.wifi.starrailexpress.util.SREItemUtils;
import org.agmas.noellesroles.init.ModItems;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/**
 * 「演员」：独赢中立。
 * 开局绑定一名观众；场上存活只剩演员+观众时开启谢幕时刻，观众击杀演员则演员独赢。
 * 演员在场时杀手/好人任一方全灭都不结束游戏（同芙兰优先级），直到时间结束（演员独赢）、
 * 演员死亡（正常结算）或谢幕时刻结束；有独立获胜条件的角色（年兽/布谷等）照常获胜，不受阻拦。
 * 观众在谢幕前死亡 → 演员继承观众的一切（职业/物品/修饰符/皮肤/名字）继续游戏；
 * 观众是影帝且影帝死亡 → 演员变失忆患者。
 */
public class ActorRole extends CustomWinnerRole {
    public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "actor");
    public static final int COLOR = 0xFFB8860B;

    public ActorRole() {
        super(ID, COLOR, false, false, MoodType.FAKE, Integer.MAX_VALUE, true);
        setNeutrals(true).setNeutralForKiller(false)   // 独赢中立（同小偷/鹈鹕）：不阻断平民提前胜利；演员存活时由 checkWin NONE 阻断结算
            .setCanIgnoreBlackout(true)   // 聚光灯与黑暗交替表演 → 不受黑灯影响
            .setCanSeeCoin(true)
            .setCanHavePassiveIncome(true)
            .setCanPickUpRevolver(false)   // 演员无法捡起地上的手枪（巡警手枪/左轮均不可拾取；商店购买不受影响）
            .setCanUseInstinctAndNightVision(true)   // Alt 直觉 + 夜视（同小丑；25 格限制由 ActorClient OBSERVER 事件实现，instinct type 保持 DEFAULT）
            .setDefaultMax(1)
            .setDefaultEnableChance(-1)
            .setDefaultEnableNeededPlayerCount(-1)
            .setCanBeRandomedByOtherRoles(false);
    }

    @Override
    public WinStatus checkWin(ServerPlayer player, WinStatus winStatus) {
        // 结算判定每 tick 都会经过这里（演员存活时，CustomWinnerClass 存活循环）：
        // 先尝试触发谢幕时刻（比 role tick 更早，消除杀手观众时的结算竞态），再按谢幕规则阻断结算。
        // 演员在场 → 分流（同芙兰优先级）：时间结束 → 演员独赢；一方阵营全灭 → 无独立获胜角色接手
        // 则 NONE 不结束；其余（NONE 普通 tick / LOOSE_END / NO_PLAYER）→ 放行。
        ActorHandler.maybeStartFinale(player.serverLevel());
        if (!ActorHandler.isActorAlive(player.serverLevel())) {
            return WinStatus.NOT_MODIFY;
        }
        // 谢幕时刻中观众以任何方式死亡（自杀/摔轨/跳车掉线等）→ 直接结束游戏，观众所在阵营获胜。
        // （被演员杀不在这里：反噬让观众不死，演员死 → 正常结算观众阵营获胜）
        WinStatus audienceWin = ActorHandler.audienceFactionWin(player.serverLevel(), false);
        if (audienceWin != null) {
            return audienceWin; // PASSENGERS / KILLERS / CUSTOM（中立观众由 win() 覆写宣布角色获胜）
        }
        // 杀手或好人一方全灭（KILLERS/PASSENGERS）：演员不直接阻断——放行让独立获胜者
        // （小偷/鹈鹕/烛台/罪人/乌鸦/阿蒙/教父/布谷/年兽/疫使/饕餮等）在自己的监听器里接手获胜；
        // 无人接手时由 ActorHandler.onAllowGameEnd 兜底 NONE（演员在场，游戏不结束）。
        // 其余入参（NONE 普通 tick / LOOSE_END / NO_PLAYER）同样放行，不干预结算。
        return WinStatus.NOT_MODIFY;
    }

    /**
     * 覆写 CustomWinnerClass 的 win() 回调：checkWin 返回 CUSTOM 时调用。
     * 谢幕时刻中中立观众死亡 → 宣布观众角色获胜（演员还活着且不能独赢）；
     * 时间耗尽演员存活 → super.win 宣布「演员获胜！」（演员独赢）。
     */
    @Override
    public void win(ServerPlayer player) {
        if (ActorHandler.declareAudienceWin(player.serverLevel())) {
            return;
        }
        super.win(player);
    }

    /**
     * 道具小刀的独立冷却（20s）：KnifeStabPayload 的冷却写死原版匕首
     * （cooldowns.addCooldown(TMMItems.KNIFE, ...)），演员拿道具小刀时原逻辑不生效，
     * 必须在这里给道具小刀补冷却。返回 true 放行击杀。
     */
    @Override
    public boolean onUseKnifeHit(Player player, Player target) {
        if (player.getMainHandItem().is(ActorItems.ACTOR_KNIFE)) {
            player.getCooldowns().addCooldown(ActorItems.ACTOR_KNIFE,
                    GameConstants.ITEM_COOLDOWNS.getOrDefault(ActorItems.ACTOR_KNIFE, 400)); // 20s，重载配置后兜底
        }
        return true;
    }

    @Override
    public void serverGameTickEvent(ServerPlayer player, SREGameWorldComponent gameWorldComponent) {
        ActorHandler.tick(player, gameWorldComponent);
    }

    @Override
    public List<ShopEntry> getShopEntries() {
        // 观众是杀手/杀手方中立 → 演员商店就是杀手商店（与杀手完全一致的道具与击杀能力）
        if (ActorHandler.isKillerSideAudience()) {
            return ShopContent.getDefaultKnifeEntries();
        }
        // 观众是好人/独赢中立 → 演员专属商店
        List<ShopEntry> entries = new ArrayList<>();

        // 万能钥匙：开任意门（125金币）
        entries.add(new ShopEntry(ModItems.MASTER_KEY.getDefaultInstance(), 125, ShopEntry.Type.TOOL) {
            @Override
            public boolean canBuy(@NotNull Player player) {
                return super.canBuy(player) && !SREItemUtils.hasItem(player, ModItems.MASTER_KEY);
            }
        });

        // 护盾试剂：服用后获得护盾（200金币，可重复购买）
        entries.add(new ShopEntry(TMMItems.DEFENSE_VIAL.getDefaultInstance(), 200, ShopEntry.Type.TOOL));

        // 巡警手枪：可击晕目标（325金币）
        entries.add(new ShopEntry(ModItems.PATROLLER_REVOLVER.getDefaultInstance(), 325, ShopEntry.Type.WEAPON) {
            @Override
            public boolean canBuy(@NotNull Player player) {
                return super.canBuy(player) && !SREItemUtils.hasItem(player, ModItems.PATROLLER_REVOLVER);
            }
        });

        // 手铐：束缚目标（125金币）
        entries.add(new ShopEntry(ModItems.HANDCUFFS.getDefaultInstance(), 125, ShopEntry.Type.TOOL) {
            @Override
            public boolean canBuy(@NotNull Player player) {
                return super.canBuy(player) && !SREItemUtils.hasItem(player, ModItems.HANDCUFFS);
            }
        });

        // 玩具枪：道具枪，开枪有演出效果但不击杀（175金币）
        ItemStack revolver = ActorItems.ACTOR_REVOLVER.getDefaultInstance();
        revolver.set(DataComponents.CUSTOM_NAME, Component.translatable("item.western_cowboy.actor_revolver"));
        revolver.set(DataComponents.LORE, new ItemLore(List.of(
                Component.translatable("item.western_cowboy.actor_revolver.desc").withStyle(ChatFormatting.GRAY))));
        entries.add(new ShopEntry(revolver, 175, ShopEntry.Type.WEAPON) {
            @Override
            public boolean canBuy(@NotNull Player player) {
                return super.canBuy(player) && !SREItemUtils.hasItem(player, ActorItems.ACTOR_REVOLVER);
            }
        });

        return entries;
    }
}
