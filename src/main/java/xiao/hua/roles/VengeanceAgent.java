package xiao.hua.roles;

import net.minecraft.server.level.ServerPlayer;
import io.wifi.starrailexpress.contract.economy.EconomyEvents.LedgerCategory;



import io.wifi.starrailexpress.api.NormalRole;

import io.wifi.starrailexpress.api.RoleSkill;

import io.wifi.starrailexpress.api.SRERole;

import io.wifi.starrailexpress.cca.SREGameWorldComponent;

import io.wifi.starrailexpress.cca.SREPlayerShopComponent;

import io.wifi.starrailexpress.index.TMMItems;

import io.wifi.starrailexpress.game.GameConstants;

import io.wifi.starrailexpress.util.ShopEntry;

import io.wifi.starrailexpress.util.SREItemUtils;

import static dev.doctor4t.wathe.util.ShopEntry.Type;

import net.minecraft.ChatFormatting;

import net.minecraft.core.component.DataComponents;

import net.minecraft.network.chat.Component;

import net.minecraft.resources.ResourceLocation;

import net.minecraft.world.item.component.ItemLore;

import net.minecraft.world.entity.LivingEntity;

import net.minecraft.world.entity.player.Player;

import net.minecraft.world.item.ItemStack;

import net.minecraft.world.item.Items;

import net.minecraft.server.MinecraftServer;

import org.jetbrains.annotations.NotNull;

import org.jetbrains.annotations.Nullable;

import xiao.hua.Huarolemods;

import xiao.hua.init.HuaItems;



import java.awt.Color;

import java.util.ArrayList;

import java.util.Collections;

import java.util.List;

import java.util.UUID;



public class VengeanceAgent extends NormalRole {

    public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("huarolemods", "vengeance_agent");

    private static final int CONTRACT_BONUS_REWARD = 100; // extra on top of base killer 100

    private static final int OTHER_KILL_REWARD = 30;      // was 20

    /** 委托目标在直觉/透视中的高亮颜色：蓝色（0xFF0000FF，纯蓝）。 */
    public static final int CONTRACT_TARGET_BLUE_COLOR = new Color(0, 0, 255).getRGB();



    public VengeanceAgent() {

        super(ID, new Color(139, 0, 0).getRGB(), false, true, SRERole.MoodType.FAKE, -1, true);

        setCanUseInstinct(true);

        setDefaultMax(1);

        setDefaultEnableNeededPlayerCount(-1);

        setDefaultEnableChance(-1);

        // 不允许翻尸体（canGetBodyItems 默认 false，删除开启调用）

        // The lens tracks its own wall-clock cooldown. Switching targets remains available while it cools down.
        RoleSkill.register(this, RoleSkill.skill(ResourceLocation.fromNamespaceAndPath("huarolemods", "vengeance_lens"),
                "skill.huarolemods.vengeance_lens", this::onAbilityUse).noAnnouncement().build());

    }



    @Override

    public void onInit(MinecraftServer server, net.minecraft.server.level.ServerPlayer player) {

        super.onInit(server, player);

        // Give initial 50 gold coins at game start

        SREPlayerShopComponent shopComponent = SREPlayerShopComponent.KEY.get(player);

        if (shopComponent != null) {

            shopComponent.award(50, LedgerCategory.MODIFIER_EFFECT);

        }

    }



    @Override

    public void onKill(Player victim, boolean spawnBody, @Nullable Player killer, ResourceLocation deathReason) {

        super.onKill(victim, spawnBody, killer, deathReason);

        

        if (killer == null) {

            return;

        }

        

        SREGameWorldComponent gameWorld = SREGameWorldComponent.KEY.get(killer.level());

        SRERole killerRole = gameWorld.getRole(killer);

        

        if (killerRole instanceof VengeanceAgent) {

            VengeanceAgentComponent component = VengeanceAgentComponent.getKey().get(killer);

            if (component != null) {

                handleVengeanceAgentKillReward(killer, victim, component);

                component.removeContractTarget(victim.getUUID());

            }

        }

    }



    private void handleVengeanceAgentKillReward(Player killer, Player victim, VengeanceAgentComponent component) {

        if (component.isContractTarget(victim.getUUID()))

            giveKillerReward(killer, CONTRACT_BONUS_REWARD);

    }



    private void giveKillerReward(Player player, int amount) {

        SREPlayerShopComponent shopComponent = SREPlayerShopComponent.KEY.get(player);

        shopComponent.award(amount, LedgerCategory.MODIFIER_EFFECT);

    }



    @Override

    public void onDeath(Player victim, boolean spawnBody, @Nullable Player killer, ResourceLocation deathReason, boolean forceDeath) {

        super.onDeath(victim, spawnBody, killer, deathReason, forceDeath);

        

        MinecraftServer server = victim.level().getServer();

        if (server == null) return;

        

        SREGameWorldComponent gameWorld = SREGameWorldComponent.KEY.get(victim.level());

        

        for (Player player : server.getPlayerList().getPlayers()) {

            if (player != victim && !player.isSpectator()) {

                SRERole role = gameWorld.getRole(player);

                if (role instanceof VengeanceAgent) {

                    VengeanceAgentComponent component = VengeanceAgentComponent.getKey().get(player);

                    if (component != null && component.isContractTarget(victim.getUUID())) {

                        if (killer != null && killer != player)

                            giveKillerReward(player, OTHER_KILL_REWARD);

                        component.removeContractTarget(victim.getUUID());

                        List<UUID> remainingTargets = component.getContractTargets();

                        if (!remainingTargets.isEmpty()) {

                            if (victim.getUUID().equals(component.getCurrentLensTarget()))

                                component.setCurrentLensTarget(remainingTargets.get(0));

                            continue;

                        }

                        component.setCurrentLensTarget(null);

                    }

                }

            }

        }

    }



    private boolean onAbilityUse(RoleSkill.RoleSkillContext context) {
        ServerPlayer player = context.player();
        VengeanceAgentComponent component = VengeanceAgentComponent.getKey().getNullable(player);
        if (component == null || !component.isLensEnabled()) return false;
        if (player.isCrouching()) return switchLensTarget(component);
        if (component.isLensOnCooldown()) return false;

        UUID target = component.getCurrentLensTarget();
        if (target == null) {
            // Keep the persisted contract order unchanged.
            List<UUID> candidates = new ArrayList<>(component.getContractTargets());
            Collections.shuffle(candidates);
            if (candidates.isEmpty()) return false;
            target = candidates.getFirst();
        }
        if (!openLensViewScreen(player, target)) return false;
        if (!target.equals(component.getCurrentLensTarget())) component.setCurrentLensTarget(target);
        component.setLensCooldown();
        component.setProtectedUntil(System.currentTimeMillis() + 2500L);
        component.startInspecting();
        return true;
    }

    private boolean switchLensTarget(VengeanceAgentComponent component) {
        List<UUID> targets = component.getContractTargets();
        if (targets.size() <= 1) return false;
        List<UUID> available = new ArrayList<>(targets);
        available.removeIf(uuid -> uuid.equals(component.getCurrentLensTarget()));
        if (available.isEmpty()) return false;
        Collections.shuffle(available);
        component.setCurrentLensTarget(available.getFirst());
        return true;
    }

    private boolean openLensViewScreen(ServerPlayer serverPlayer, UUID targetUuid) {
        ServerPlayer targetPlayer = serverPlayer.server.getPlayerList().getPlayer(targetUuid);
        if (targetPlayer == null) return false;
        return serverPlayer.openMenu(new net.fabricmc.fabric.api.screenhandler.v1.ExtendedScreenHandlerFactory<UUID>() {

            @Override

            public UUID getScreenOpeningData(net.minecraft.server.level.ServerPlayer opener) {

                return targetUuid;

            }



            @Override

            public Component getDisplayName() {

                return Component.translatable("screen.huarolemods.lens_view", targetPlayer.getName().getString());

            }



            @Override

            public net.minecraft.world.inventory.AbstractContainerMenu createMenu(int syncId, net.minecraft.world.entity.player.Inventory inv, Player player) {

                return new xiao.hua.client.screen.LensViewScreenHandler(syncId, inv, targetPlayer);

            }

        }).isPresent();

    }



    @Override

    public boolean allowDeath(Player victim, @Nullable Player killer, ResourceLocation deathReason, boolean spawnBody) {

        SREGameWorldComponent gameWorld = SREGameWorldComponent.KEY.get(victim.level());

        SRERole victimRole = gameWorld.getRole(victim);

        

        if (victimRole instanceof VengeanceAgent) {

            VengeanceAgentComponent component = VengeanceAgentComponent.getKey().get(victim);

            if (component != null && component.isProtected())

                return false;

        }

        return super.allowDeath(victim, killer, deathReason, spawnBody);

    }



    @Override

    public List<ShopEntry> getShopEntries() {

        List<ShopEntry> entries = new ArrayList<>();

        entries.add(new ShopEntry(HuaItems.VENGEANCE_KNIFE.getDefaultInstance(), 100, ShopEntry.Type.WEAPON) {

            @Override

            public boolean canBuy(@NotNull Player player) {

                return super.canBuy(player) && !SREItemUtils.hasItem(player, HuaItems.VENGEANCE_KNIFE);

            }



            @Override

            public boolean onBuy(@NotNull Player player) {

                if (!super.onBuy(player)) return false;


                return true;

            }

        });



        ItemStack revolver = TMMItems.REVOLVER.getDefaultInstance();

        revolver.set(DataComponents.CUSTOM_NAME, Component.translatable("item.huarolemods.robber_pistol"));

        revolver.set(DataComponents.LORE, new ItemLore(List.of(Component.translatable("item.huarolemods.robber_pistol.desc").withStyle(ChatFormatting.GRAY))));

        entries.add(new ShopEntry(revolver, 290, ShopEntry.Type.WEAPON) {

            @Override

            public boolean canBuy(@NotNull Player player) {

                return super.canBuy(player) && !SREItemUtils.hasItem(player, TMMItems.REVOLVER);

            }



            @Override

            public boolean onBuy(@NotNull Player player) {

                if (!super.onBuy(player)) return false;


                return true;

            }

        });



        entries.add(new ShopEntry(TMMItems.PSYCHO_MODE.getDefaultInstance(), 400, ShopEntry.Type.WEAPON) {

            @Override

            public boolean onBuy(@NotNull Player player) {

                return io.wifi.starrailexpress.cca.SREPlayerShopComponent.usePsychoMode(player);

            }



            @Override

            public boolean canBuy(@NotNull Player player) {

                if (!super.canBuy(player))

                    return false;

                if (SREItemUtils.hasItem(player, TMMItems.PSYCHO_MODE))

                    return false;

                io.wifi.starrailexpress.cca.SREPlayerPsychoComponent psychoComponent = io.wifi.starrailexpress.cca.SREPlayerPsychoComponent.KEY.maybeGet(player).orElse(null);

                if (psychoComponent != null && psychoComponent.psychoTicks > 0)

                    return false;

                return true;

            }

        });

        entries.add(new ShopEntry(TMMItems.LOCKPICK.getDefaultInstance(), 90, ShopEntry.Type.TOOL) {

            @Override

            public boolean canBuy(@NotNull Player player) {

                return super.canBuy(player) && !SREItemUtils.hasItem(player, TMMItems.LOCKPICK);

            }



            @Override

            public boolean onBuy(@NotNull Player player) {

                if (!super.onBuy(player)) return false;


                return true;

            }

        });

        entries.add(new ShopEntry(TMMItems.CROWBAR.getDefaultInstance(), 35, ShopEntry.Type.TOOL) {

            @Override

            public boolean canBuy(@NotNull Player player) {

                return super.canBuy(player) && !SREItemUtils.hasItem(player, TMMItems.CROWBAR);

            }



            @Override

            public boolean onBuy(@NotNull Player player) {

                if (!super.onBuy(player)) return false;


                return true;

            }

        });

        entries.add(new ShopEntry(TMMItems.BODY_BAG.getDefaultInstance(), 90, ShopEntry.Type.TOOL) {

            @Override

            public boolean canBuy(@NotNull Player player) {

                return super.canBuy(player) && !SREItemUtils.hasItem(player, TMMItems.BODY_BAG);

            }



            @Override

            public boolean onBuy(@NotNull Player player) {

                if (!super.onBuy(player)) return false;


                return true;

            }

        });

        entries.add(new ShopEntry(TMMItems.POISON_VIAL.getDefaultInstance(), 150, ShopEntry.Type.WEAPON) {

            @Override

            public boolean canBuy(@NotNull Player player) {

                return super.canBuy(player) && !SREItemUtils.hasItem(player, TMMItems.POISON_VIAL);

            }



            @Override

            public boolean onBuy(@NotNull Player player) {

                if (!super.onBuy(player)) return false;


                return true;

            }

        });

        entries.add(new ShopEntry(TMMItems.GRENADE.getDefaultInstance(), 390, ShopEntry.Type.WEAPON) {

            @Override

            public boolean canBuy(@NotNull Player player) {

                return super.canBuy(player) && !SREItemUtils.hasItem(player, TMMItems.GRENADE);

            }



            @Override

            public boolean onBuy(@NotNull Player player) {

                if (!super.onBuy(player)) return false;


                return true;

            }

        });

        entries.add(new ShopEntry(HuaItems.VENGEANCE_LENS.getDefaultInstance(), 125, ShopEntry.Type.TOOL) {

            @Override

            public boolean onBuy(Player player) {

                if (!(player instanceof net.minecraft.server.level.ServerPlayer serverPlayer)) {

                    return false;

                }

                SREPlayerShopComponent shopComponent = SREPlayerShopComponent.KEY.get(serverPlayer);

                if (shopComponent.balance < 125)

                    return false;

                VengeanceAgentComponent component = VengeanceAgentComponent.getKey().get(serverPlayer);

                if (component != null && !component.isLensEnabled()) {

                    // 注意：扣款由 SRE 商店框架在 onBuy 成功后自动执行，这里不再手动扣（避免双扣）

                    component.enableLens();

                    List<UUID> targets = component.getContractTargets();

                    if (!targets.isEmpty()) {

                        // 复制后再洗（同 checkLens 的理由：内部 List 就地洗牌不 sync()，会与存档分叉）

                        List<UUID> shuffled = new ArrayList<>(targets);

                        Collections.shuffle(shuffled);

                        component.setCurrentLensTarget(shuffled.get(0));

                    }

                    return true;

                }

                return false;

            }



            @Override

            public boolean canBuy(@NotNull Player player) {

                SREPlayerShopComponent shopComponent = SREPlayerShopComponent.KEY.maybeGet(player).orElse(null);

                VengeanceAgentComponent component = VengeanceAgentComponent.getKey().maybeGet(player).orElse(null);

                return shopComponent != null && component != null && !component.isLensEnabled() && shopComponent.balance >= 125;

            }



            @Override

            public boolean canDisplay(@NotNull Player player) {

                VengeanceAgentComponent component = VengeanceAgentComponent.getKey().maybeGet(player).orElse(null);

                if (component == null)

                    return true;

                return !component.isLensEnabled();

            }

        });



        ItemStack contractPaper = Items.PAPER.getDefaultInstance();

        contractPaper.set(DataComponents.CUSTOM_NAME, Component.translatable("item.huarolemods.reset_contract"));

        entries.add(new ShopEntry(contractPaper, 30, ShopEntry.Type.TOOL) {

            @Override

            public boolean canBuy(@NotNull Player player) {

                if (!super.canBuy(player))

                    return false;

                VengeanceAgentComponent component = VengeanceAgentComponent.getKey().get(player);

                return component != null && component.getContractTargets().isEmpty();

            }



            @Override

            public boolean canDisplay(@NotNull Player player) {

                VengeanceAgentComponent component = VengeanceAgentComponent.getKey().get(player);

                return component != null && component.getContractTargets().isEmpty();

            }



            @Override

            public boolean onBuy(Player player) {

                if (!(player instanceof net.minecraft.server.level.ServerPlayer serverPlayer)) {

                    return false;

                }

                SREPlayerShopComponent shopComponent = SREPlayerShopComponent.KEY.get(serverPlayer);

                if (shopComponent.balance < 30)

                    return false;

                VengeanceAgentComponent component = VengeanceAgentComponent.getKey().get(serverPlayer);

                if (component != null && component.getContractTargets().isEmpty()) {

                    // 注意：扣款由 SRE 商店框架在 onBuy 成功后自动执行，这里不再手动扣（避免双扣）

                    SREGameWorldComponent gameWorld = SREGameWorldComponent.KEY.get(serverPlayer.level());

                    List<net.minecraft.server.level.ServerPlayer> candidates = new ArrayList<>();

                    for (net.minecraft.server.level.ServerPlayer onlinePlayer : serverPlayer.server.getPlayerList().getPlayers()) {

                        if (onlinePlayer != serverPlayer && !onlinePlayer.isSpectator() && onlinePlayer.isAlive()) {

                            SRERole role = gameWorld.getRole(onlinePlayer);

                            // 目标只能是好人阵营玩家：杀手阵营、杀手中立与所有其他中立（独赢/中立）都排除。
                            // role.isInnocent() 只对好人阵营成立；isNeutrals() 覆盖独赢中立与各类中立，
                            // 另显式排除 neutralForKiller / neutralForInnocent 与 killerTeam，兼容旧角色实现。

                            if (role != null && role.isInnocent() && !role.isNeutrals()

                                    && !role.isNeutralForKiller() && !role.isNeutralForInnocent()

                                    && !gameWorld.isKillerTeamRole(role))

                                candidates.add(onlinePlayer);

                        }

                    }

                    // 空池必须短路：原 Math.max(1, …) 在池为空时 get(0) 抛 IndexOutOfBounds，

                    // 而且是炸在 SRE 商店 onBuy 回调里——玩家只看到「买完没反应」，日志里一条堆栈

                    if (candidates.isEmpty()) {

                        Huarolemods.LOGGER.warn("[连环杀手] {} 购买契约时无可选目标（在场 {} 人，其余均为杀手阵营/中立/观众/已阵亡）",

                                serverPlayer.getName().getString(), serverPlayer.server.getPlayerList().getPlayers().size());

                        return false;

                    }

                    Collections.shuffle(candidates);

                    int count = Math.min(2, candidates.size());

                    for (int i = 0; i < count; i++)

                        component.addContractTarget(candidates.get(i).getUUID());

                    if (!component.getContractTargets().isEmpty())

                        component.setCurrentLensTarget(component.getContractTargets().get(0));

                    return true;

                }

                return false;

            }

        });



        return entries;

    }

}

