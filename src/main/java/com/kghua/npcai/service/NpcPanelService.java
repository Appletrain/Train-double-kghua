package com.kghua.npcai.service;

import com.kghua.npcai.NpcAiMod;
import com.kghua.npcai.block.NpcModelBlock;
import com.kghua.npcai.data.NpcAdminStorage;
import com.kghua.npcai.data.NpcData;
import com.kghua.npcai.data.NpcDataManager;
import com.kghua.npcai.data.PlayerMapGroupStorage;
import com.kghua.npcai.data.Questionnaire;
import com.kghua.npcai.data.QuestionnaireStorage;
import com.kghua.npcai.item.NpcAdminToolItem;
import com.kghua.npcai.mailbridge.MailBridge;
import com.kghua.npcai.network.OpenNpcChatPacket;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

/**
 * 模型 NPC 的交互分发（S3，服务端唯一入口）。
 *
 * <p>来路：① 基部命中 → {@code NpcModelBlock.useWithoutItem}；② 动画四肢/手机伸出
 * 选中盒的部分 → 客户端补命中 {@code NpcModelClickHandler} → {@code NpcInteractC2S}。
 * 两条来路都收敛到 {@link #dispatch}，分发规则一处维护。
 *
 * <p>分发：
 * <ul>
 *   <li>主手=NPC 管理手杖 且 {@code isAdmin} → 管理端（{@code openAdminScreen}，数据=共用单例）；</li>
 *   <li>主手=NPC 管理手杖 但非管理员 → 提示拒绝（保持旧实体体系语义）；</li>
 *   <li>其余手持物/空手 → 用户面板（{@code OpenNpcChatPacket}，计数逻辑原样搬自
 *       CustomerServiceNpcEntity.interact()——旧实体体系退役后这里是唯一来路）。</li>
 * </ul>
 *
 * <p>防护：C2S 上报的 pos 必须仍是模型 NPC 方块、且玩家与方块中心距离 ≤64 格
 * （客户端改包不能隔维度/超距开面板）。
 */
public final class NpcPanelService {

    /** 交互距离上限（格）：远超正常触达，仅防改包远距触发。 */
    private static final double MAX_DIST_SQ = 64.0 * 64.0;

    private NpcPanelService() {}

    public static void dispatch(ServerPlayer player, BlockPos pos) {
        Level level = player.level();
        BlockState state = level.getBlockState(pos);
        if (!(state.getBlock() instanceof NpcModelBlock)) {
            return;   // 已不是模型 NPC（被拆/被换）：静默忽略
        }
        if (player.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5) > MAX_DIST_SQ) {
            return;   // 超距：改包防御
        }

        if (player.getItemInHand(InteractionHand.MAIN_HAND).getItem() instanceof NpcAdminToolItem) {
            if (!NpcAdminStorage.isAdmin(player.getUUID())) {
                player.sendSystemMessage(Component.literal("§c您不是NPC管理员，无法打开NPC管理端"));
                return;
            }
            NpcAiMod.openAdminScreen(player, pos);
            return;
        }

        // 用户面板：未读邮件/未填问卷计数（原 CustomerServiceNpcEntity.interact() 逻辑原样搬迁）
        int mailCount = 0;
        try {
            mailCount = MailBridge.getUnreadCount(player);
        } catch (Exception ignored) {
        }
        int questionnaireCount = 0;
        try {
            String playerName = player.getName().getString();
            java.util.UUID playerUuid = player.getUUID();
            for (Questionnaire q : QuestionnaireStorage.loadAll()) {
                if (q.isActive() && !q.hasResponded(playerUuid, playerName)) {
                    questionnaireCount++;
                }
            }
        } catch (Exception ignored) {
        }

        NpcData data = NpcDataManager.mainNpcData();
        ServerPlayNetworking.send(player, new OpenNpcChatPacket(
            data.getDisplayName(), 0, player.getUUID().toString(),
            PlayerMapGroupStorage.isMember(player.getUUID()),
            mailCount, questionnaireCount,
            NpcAdminStorage.isAdmin(player.getUUID()),
            player.hasPermissions(2)
        ));
    }
}
