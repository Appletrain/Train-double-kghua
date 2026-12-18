package com.cowboymod.modifier;

import com.cowboymod.CowboyMod;
import io.wifi.starrailexpress.api.CoinOperationApi;
import net.minecraft.resources.ResourceLocation;
import org.agmas.harpymodloader.modifiers.HMLModifiers;
import org.agmas.harpymodloader.modifiers.SREModifier;

/**
 * 十个新修饰符（用户 2026-11-13 需求）。
 *
 * <p>全部走上游 {@code SREModifier} 系统：{@code HMLModifiers.registerModifier} 注册后即进入
 * 每局随机池（{@code SREMurderGameMode.assignModifiers} → {@code getRoundMaxCount}），
 * 无需改随机分配核心。{@code killerOnly/civilianOnly} 都传 false，任何阵营都可能抽到。
 *
 * <p>概率口径 = 上游 {@code spawnInfo.enableChance}：万分比，每次开局掷
 * {@code random.nextInt(0,10000) > chance → 0}。默认 2000~3000，集中在这里调。
 *
 * <p>本类在 {@code CowboyMod.onInitialize()} 里调用一次；客户端也会跑（
 * {@code WorldModifierComponent} 同步是按 {@code HMLModifiers.MODIFIERS} 的 id 反序列化的，
 * 客户端没注册就会整条丢失）。
 */
public final class CowboyModifiers {

    /** 替罪触发概率（每个合格替罪者独立掷骰，1%）。调试时可临时改 1.0。 */
    public static final double SCAPEGOAT_RATE = 0.01D;

    // ---- 每局是否进入候选池的概率（万分比）----
    public static final int CHANCE_SCAPEGOAT = 2000;
    public static final int CHANCE_ENERGY_STORAGE = 3000;
    public static final int CHANCE_DISASTER = 3000;
    public static final int CHANCE_FORTUNE = 3000;
    public static final int CHANCE_OBLIVION = 3000;
    public static final int CHANCE_KARMA = 2000;
    public static final int CHANCE_GIGANTISM = 3000;
    public static final int CHANCE_SPIRIT_SENSE = 3000;
    public static final int CHANCE_SILENCE = 2000;
    public static final int CHANCE_FLASH_DEATH = 3000;

    public static SREModifier SCAPEGOAT;        // 替罪
    public static SREModifier ENERGY_STORAGE;   // 储能
    public static SREModifier DISASTER;         // 招灾
    public static SREModifier FORTUNE;          // 强运
    public static SREModifier OBLIVION;         // 忘忧
    public static SREModifier KARMA;            // 因果
    public static SREModifier GIGANTISM;        // 巨化
    public static SREModifier SPIRIT_SENSE;     // 灵闻
    public static SREModifier SILENCE;          // 缄默
    public static SREModifier FLASH_DEATH;      // 爆闪

    private static boolean registered = false;

    private CowboyModifiers() {}

    public static void register() {
        if (registered) return;
        registered = true;

        SCAPEGOAT = reg("scapegoat", 0xFFB4B4, CHANCE_SCAPEGOAT);
        ENERGY_STORAGE = reg("energy_storage", 0x7FD4C1, CHANCE_ENERGY_STORAGE);
        DISASTER = reg("disaster", 0x6A7BDD, CHANCE_DISASTER);
        FORTUNE = reg("fortune", 0xFFD24A, CHANCE_FORTUNE);
        OBLIVION = reg("oblivion", 0x9FB4FF, CHANCE_OBLIVION);
        KARMA = reg("karma", 0xCC7BFF, CHANCE_KARMA);
        GIGANTISM = reg("gigantism", 0xFF8C42, CHANCE_GIGANTISM);
        SPIRIT_SENSE = reg("spirit_sense", 0x66E0FF, CHANCE_SPIRIT_SENSE);
        SILENCE = reg("silence", 0x8A8AA8, CHANCE_SILENCE);
        FLASH_DEATH = reg("flash_death", 0xFFFF66, CHANCE_FLASH_DEATH);

        // 事件型修饰符（服务端 + 客户端都注册，客户端事件不会触发但无害）
        ScapegoatHandler.register();
        DisasterHandler.register();
        KarmaHandler.register();
        SpiritSenseHandler.register();
        FlashDeathHandler.register();
        CoinOperationApi.BEFORE_DEBIT.register(StorageGuard::blockDebit);
        FortuneHandler.register();
        ModifierLifecycle.register();
    }

    /** 全部 id（不含命名空间），供指令补全使用。 */
    public static java.util.List<String> ids() {
        return java.util.List.of("scapegoat", "energy_storage", "disaster", "fortune", "oblivion",
                "karma", "gigantism", "spirit_sense", "silence", "flash_death");
    }

    /** 按 id 查修饰符：接受 {@code scapegoat} 或 {@code western_cowboy:scapegoat}。 */
    public static SREModifier byId(String raw) {
        if (raw == null) return null;
        String path = raw.contains(":") ? raw.substring(raw.indexOf(':') + 1) : raw;
        return switch (path) {
            case "scapegoat" -> SCAPEGOAT;
            case "energy_storage" -> ENERGY_STORAGE;
            case "disaster" -> DISASTER;
            case "fortune" -> FORTUNE;
            case "oblivion" -> OBLIVION;
            case "karma" -> KARMA;
            case "gigantism" -> GIGANTISM;
            case "spirit_sense" -> SPIRIT_SENSE;
            case "silence" -> SILENCE;
            case "flash_death" -> FLASH_DEATH;
            default -> null;
        };
    }

    private static SREModifier reg(String path, int color, int chance) {
        SREModifier modifier = new SREModifier(
                ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, path),
                color, null, null, false, false);
        modifier.setDefaultMax(1);
        modifier.setDefaultEnableChance(chance);
        return HMLModifiers.registerModifier(modifier);
    }
}
