package com.kghua.npcai.block;

import com.kghua.npcai.NpcAiMod;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * 模型 NPC 方块实体（S3）：<b>零状态渲染锚点</b>。
 *
 * <p>模型数据（几何/动画）在 {@code assets/western_cowboy/npc_model.txt}（NpcModelData 单例）；
 * NPC 的「名字/皮肤/装备/传送点…」等业务数据仍只存一份（NpcDataManager 的单例 NpcData，
 * 所有模型 NPC 共用——用户口径「所有模型NPC共用一份数据、所有npc数据一个都不能删」）。
 * 本 BE 不持任何状态：渲染所需的唯一变量是方块位置（动画相位 = pos.hashCode() 去同步）。
 */
public class NpcModelBlockEntity extends BlockEntity {

    public NpcModelBlockEntity(BlockPos pos, BlockState state) {
        super(NpcAiMod.NPC_MODEL_BE, pos, state);
    }
}
