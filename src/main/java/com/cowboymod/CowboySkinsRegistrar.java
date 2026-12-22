package com.cowboymod;

import com.cowboymod.grenade.YuebingGrenade;
import com.cowboymod.knife.KgRevolver;
import com.cowboymod.knife.KgSword;
import com.cowboymod.knife.NewYearRevolver;
import com.cowboymod.knife.YiyiBlade;
import com.cowboymod.knife.YiyiHolyBlade;
import com.cowboymod.skin.SkinProviderScope;
import com.habitrain.lottery.api.skin.HabiSkinApi;
import com.habitrain.lottery.api.skin.SkinEffects;
import com.habitrain.lottery.api.skin.SkinRegistrar;

/**
 * HabiTrain Lottery {@code habitrain_lottery_skins} entrypoint for {@code western_cowboy}.
 * Registers declarative skin definitions, animations, impacts and sound toggles atomically
 * via {@link SkinProviderScope} and {@code HabiSkinApi}.
 */
public final class CowboySkinsRegistrar implements SkinRegistrar {

    @Override
    public void registerSkins() {
        SkinProviderScope.run(CowboyMod.MOD_ID, () -> {
            YuebingGrenade.registerSkins();
            YiyiBlade.registerSkins();
            YiyiHolyBlade.registerSkins();
            KgRevolver.registerSkins();
            NewYearRevolver.registerSkins();
            KgSword.registerSkins();

            CowboyMod.LOGGER.info(
                "[{}] 皮肤提供者注册完成：HabiSkinApi v{} + SkinEffects v{}",
                CowboyMod.MOD_ID, HabiSkinApi.API_VERSION, SkinEffects.API_VERSION);
        });
    }
}
