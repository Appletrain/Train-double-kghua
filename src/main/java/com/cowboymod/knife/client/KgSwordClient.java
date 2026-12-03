package com.cowboymod.knife.client;

import com.cowboymod.knife.KgSword;
import com.kghua.npcai.data.NpcModelData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

/**
 * 「K护手剑」（球棒皮）的第一人称接管（3.4.86）。
 *
 * <p>本类只回答两件事：这件物品是不是我、本地玩家此刻该画哪一段。时间推进与挥棒序号
 * 都在 {@link KgSwordAnim}（它同时供第三人称用，所有玩家共享同一份状态）。
 *
 * <p>用户口径（2026-11-11）：「拿出时先播放拿出动画，然后停留在播放动作结尾，第一次挥棒
 * 播放挥动1，然后停留在挥动1动作结尾，下一次挥棒播放挥动2，然后也停留在结尾，第三次则为
 * 挥动3，也停留在结尾，再下一次就重回挥动1，以此循环。」—— 作者重做后是<b>四段挥击</b>：
 * 拿出（0.375s）→ 挥动1（0.5s）→ 挥动2（0.66667s）→ 挥动3（0.5s）→ 挥动4（0.75s）
 * → 回到挥动1。每段都「播完停在末帧」，没有待机段、没有循环。
 *
 * <p>五段接缝逐骨对齐（拿出末帧 = 挥动1首帧 … 挥动4末帧 = 挥动1首帧，差值 0），
 * 停住再起下一段不会跳。
 *
 * <p>模型自带双臂（{@code Right Arm} / {@code Left Arm} 都有完整关键帧），所以两条胳膊都藏；
 * {@link #extraSwingPivot()} 返回 null —— 挥动1..4 本身已是完整一击，不叠原版下劈。
 */
public final class KgSwordClient implements ViewmodelSkin {

    public static final KgSwordClient INSTANCE = new KgSwordClient();

    public static final ResourceLocation DRAW = id("kg_sword_draw.txt");
    public static final ResourceLocation SWING1 = id("kg_sword_swing1.txt");
    public static final ResourceLocation SWING2 = id("kg_sword_swing2.txt");
    public static final ResourceLocation SWING3 = id("kg_sword_swing3.txt");
    public static final ResourceLocation SWING4 = id("kg_sword_swing4.txt");

    private KgSwordClient() {}

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath("western_cowboy", path);
    }

    // ────────────────────────── ViewmodelSkin ──────────────────────────

    @Override
    public String id() {
        return KgSword.ENTRY;
    }

    @Override
    public boolean owns(ItemStack stack) {
        return KgSword.isKgSword(stack);
    }

    @Override
    public Clip clip(AbstractClientPlayer player, float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        // 只有本地玩家走第一人称视图模型；别人的动作由第三人称渲染器负责
        if (mc.player != player || mc.level == null) return null;
        if (player.isScoping()) return null;
        if (!KgSword.isKgSword(player.getMainHandItem())) return null;
        return new Clip(KgSwordAnim.model(player), KgSwordAnim.time(player, partialTick));
    }

    @Override
    public boolean hidesRightArm() {
        return true;
    }

    @Override
    public boolean hidesLeftArm() {
        return true;
    }

    @Override
    public float[] extraSwingPivot() {
        return null;   // 挥动1..4 已含完整一击，不叠原版下劈
    }

    // ────────────────────────── 注册 / 预载 ──────────────────────────

    public static void preload() {
        NpcModelData.get(DRAW);
        NpcModelData.get(SWING1);
        NpcModelData.get(SWING2);
        NpcModelData.get(SWING3);
        NpcModelData.get(SWING4);
    }

    public static void register() {
        KgSwordAnim.register();
    }
}
