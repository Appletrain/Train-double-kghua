package com.kghua.npcai.block;

import com.kghua.npcai.data.NpcAdminStorage;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.Block;

/**
 * 模型 NPC 放置物品（S3）：进创造栏「列车AI客服」；<b>只有 NPC 管理员能放置</b>
 * （服务端权威校验，放置不限量）。
 *
 * <p>权限口径 = {@link NpcAdminStorage#isAdmin}（与手杖管理端同一份名单），按用户口径
 * 不另加 OP 旁路——非管理员右键直接被拒并提示。
 */
public class NpcModelBlockItem extends BlockItem {

    public NpcModelBlockItem(Block block, Properties properties) {
        super(block, properties);
    }

    @Override
    public InteractionResult useOn(UseOnContext ctx) {
        Player player = ctx.getPlayer();
        if (player != null && !NpcAdminStorage.isAdmin(player.getUUID())) {
            if (!ctx.getLevel().isClientSide) {
                player.displayClientMessage(
                    Component.literal("§c您不是NPC管理员，无法放置模型NPC！"), true);
            }
            return InteractionResult.FAIL;
        }
        return super.useOn(ctx);
    }
}
