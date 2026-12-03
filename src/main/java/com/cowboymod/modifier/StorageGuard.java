package com.cowboymod.modifier;

import net.minecraft.world.entity.player.Player;

/**
 * 储能：「钱不能被别人拿走 / 不能塞进信封」的**外部流出**守卫。
 *
 * <p>真实余额始终在 {@code SREPlayerShopComponent.balance} 里（能消费、能买、能吃强运），
 * 这里只挡"别人发起的转移"。已接的写入点：
 * <ul>
 *   <li>{@code ThiefPlayerComponent#stealMoney} —— 小偷整条偷钱取消（{@code ThiefStorageMixin}）。</li>
 *   <li>{@code BanditPlayerComponent#handleKilledVictim} —— 强盗分钱读成 0，技能通知保留
 *       （{@code BanditStorageMixin}）。</li>
 *   <li>{@code PassbookItem#depositMoney} —— 禁止存入；取出自己以前的钱允许
 *       （{@code PassbookStorageMixin}）。</li>
 * </ul>
 *
 * <p><b>已知例外（编译器 lambda，无法稳定命中，暂不接）</b>：
 * ① {@code TraitorAndModifiers} 里 {@code MONEY_GRUBBER} 的杀手 40% 扣款；
 * ② 东方 {@code nitori_exchange} 从目标扣 200。两者都写在 lambda 方法里，按实际字节码
 * 定位不稳定；实机若确认影响明显，再单独处理。
 *
 * <p>商店购买、技能消耗、邮差邮费属于"自己消费"，一律放行。
 */
public final class StorageGuard {

    private StorageGuard() {}

    /** 该玩家的金币是否处于"储存"状态（外部不可见、不可转移）。 */
    public static boolean isStored(Player player) {
        return ModifierUtil.has(player, CowboyModifiers.ENERGY_STORAGE);
    }
}
