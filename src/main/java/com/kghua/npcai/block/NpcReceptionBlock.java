package com.kghua.npcai.block;

import com.kghua.npcai.data.NpcModelData;
import com.mojang.serialization.MapCodec;
import net.minecraft.world.level.block.BaseEntityBlock;

/**
 * 接待 NPC 方块：与「玩手机」模型 NPC 完全同功能（放置/拆除/右键面板/共用 NpcDataManager），
 * 只是渲染数据换成 {@link NpcModelData#RECEPTION_MODEL_ID}（接待动画22s，22.75s 循环，Alex 体型）。
 *
 * <p>共享 {@link NpcModelBlockEntity} 与 {@code NPC_MODEL_BE} 方块实体类型；
 * 碰撞盒/朝向/管理员门闸全部继承 {@link NpcModelBlock}。
 */
public class NpcReceptionBlock extends NpcModelBlock {
    public NpcReceptionBlock(Properties properties) {
        super(properties);
    }

    @Override
    protected MapCodec<? extends BaseEntityBlock> codec() {
        return simpleCodec(NpcReceptionBlock::new);
    }

    @Override
    public NpcModelData.Model model() {
        return NpcModelData.get(NpcModelData.RECEPTION_MODEL_ID);
    }
}
