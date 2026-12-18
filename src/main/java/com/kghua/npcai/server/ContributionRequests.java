package com.kghua.npcai.server;

import com.kghua.npcai.data.Contribution;
import com.kghua.npcai.data.ContributionRewardStorage;
import com.kghua.npcai.data.ContributionStorage;
import com.kghua.npcai.data.NpcAdminStorage;
import com.kghua.npcai.network.ApproveContributionPacket;
import com.kghua.npcai.network.LikeContributionPacket;
import com.kghua.npcai.network.RequestContributionsPacket;
import com.kghua.npcai.network.SaveContributionRewardsPacket;
import com.kghua.npcai.network.SubmitContributionPacket;
import com.kghua.npcai.network.SyncContributionRewardsPacket;
import com.kghua.npcai.network.SyncContributionsPacket;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import static com.kghua.npcai.NpcAiMod.LOGGER;
import static com.kghua.npcai.NpcAiMod.isNpcAdminOrOp;
import static com.kghua.npcai.mailbridge.NpcMailRewards.sendRewardMail;

public final class ContributionRequests {
    private ContributionRequests() {}

    public static void register() {
        // 玩家提交投稿
        ServerPlayNetworking.registerGlobalReceiver(SubmitContributionPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                String title = payload.title().trim();
                if (title.isEmpty()) {
                    player.sendSystemMessage(Component.literal("§c投稿标题不能为空"));
                    return;
                }
                if (!Contribution.TYPE_ROLE.equals(payload.contributionType())
                    && !Contribution.TYPE_MODIFIER.equals(payload.contributionType())) {
                    player.sendSystemMessage(Component.literal("§c投稿类型无效"));
                    return;
                }
                // 角色投稿必须选择阵营（修饰符投稿无阵营概念）
                String faction = payload.faction().trim();
                if (Contribution.TYPE_ROLE.equals(payload.contributionType())
                    && !java.util.Arrays.asList(Contribution.FACTIONS).contains(faction)) {
                    player.sendSystemMessage(Component.literal("§c请选择阵营"));
                    return;
                }
                // 每期投稿上限：角色+修饰符两个分区合计最多5个
                if (ContributionStorage.countSubmissions(player.getUUID(), Contribution.getCurrentPeriod())
                    >= ContributionStorage.MAX_SUBMISSIONS_PER_PERIOD) {
                    player.sendSystemMessage(Component.literal("§c本期两个分区合计最多投稿" + ContributionStorage.MAX_SUBMISSIONS_PER_PERIOD + "个内容"));
                    return;
                }
                Contribution c = new Contribution(UUID.randomUUID());
                c.setType(payload.contributionType());
                c.setTitle(title);
                c.setShortDesc(payload.shortDesc().trim());
                c.setDescription(payload.description().trim());
                c.setShop(payload.shop().trim());
                c.setBackground(payload.background().trim());
                c.setFaction(faction);
                c.setAuthorName(player.getName().getString());
                c.setAuthorId(player.getUUID());
                c.setCreatedAt(System.currentTimeMillis());
                c.setPeriod(Contribution.getCurrentPeriod());
                c.setApproved(true); // 10-08 免审改版：提交即发布，无需审核
                ContributionStorage.save(c);
                // 10-08 免审改版：奖励=每期各分区（角色/修饰符）点赞前三名固定 50/30/20 K币，期未结算时发邮件
                player.sendSystemMessage(Component.literal("§a投稿成功，已直接发布！每期各分区点赞前三名可获 50/30/20 K币奖励"));
                LOGGER.info("New contribution '{}' by {}", c.getTitle(), c.getAuthorName());
            });
        });

        // 请求投稿列表
        ServerPlayNetworking.registerGlobalReceiver(RequestContributionsPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                sendContributionsTo(player);
            });
        });

        // 点赞/取消点赞
        ServerPlayNetworking.registerGlobalReceiver(LikeContributionPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                // 不能给自己的投稿点赞
                Contribution likeTarget = ContributionStorage.get(payload.contributionId());
                if (likeTarget != null
                    && likeTarget.getAuthorId() != null
                    && likeTarget.getAuthorId().equals(player.getUUID())) {
                    player.sendSystemMessage(Component.literal("§c不能给自己的投稿点赞"));
                    return;
                }
                Boolean result = ContributionStorage.toggleLike(player.getUUID(), payload.contributionId());
                if (result == null) {
                    player.sendSystemMessage(Component.literal("§c投稿不存在或今日点赞次数已用完"));
                    return;
                }
                if (result) {
                    player.sendSystemMessage(Component.literal("§a点赞成功！今日剩余 " + ContributionStorage.getRemainingLikes(player.getUUID()) + " 次"));
                } else {
                    player.sendSystemMessage(Component.literal("§7已取消点赞"));
                }
                sendContributionsTo(player);
            });
        });

        // 管理端审核投稿（10-08 免审改版后为兼容路径：通过=仅改归属期不再发奖励；不通过=删除作品+发驳回邮件）
        ServerPlayNetworking.registerGlobalReceiver(ApproveContributionPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer player = context.player();
                try {
                    // 仅管理端可审核
                    if (!isNpcAdminOrOp(player)) {
                        return;
                    }
                    Contribution c = ContributionStorage.get(payload.contributionId());
                    if (c == null) {
                        return;
                    }
                    // 防重复处理：已发布的作品忽略重复点击
                    if (c.isApproved()) {
                        return;
                    }
                    if (payload.approved()) {
                        // 审核通过：作品归属期数 = 审核通过时间所在期
                        // 10-08 免审改版：此路径不再发放奖励（奖励=每期各分区点赞前三名固定 K币，期未结算发邮件）
                        c.setApproved(true);
                        c.setPeriod(Contribution.getCurrentPeriod());
                        ContributionStorage.save(c);
                        player.sendSystemMessage(Component.literal("§a已审核通过：" + c.getTitle()));
                        LOGGER.info("Contribution approved by {}: {}", player.getName().getString(), c.getTitle());
                    } else {
                        // 审核不通过：直接删除作品 + 发送驳回邮件（无奖励）
                        if (!sendRewardMail(context.server(), c.getAuthorId(), c.getAuthorName(), "投稿驳回！",
                                "您的投稿由于特殊原因没有通过审核，无法领取投稿奖励。", 0,
                                "contribution-rejected:" + c.getId())) {
                            player.sendSystemMessage(Component.literal("§c驳回邮件发布保存失败，作品保留以便重试"));
                            return;
                        }
                        String title = c.getTitle();
                        ContributionStorage.delete(c.getId());
                        player.sendSystemMessage(Component.literal("§a已驳回并删除投稿：" + title));
                        LOGGER.info("Contribution rejected by {}: {}", player.getName().getString(), title);
                    }
                } catch (Exception e) {
                    LOGGER.error("Failed to process contribution approval {}", payload.contributionId(), e);
                } finally {
                    // 无论成功失败都刷新管理端列表，保证结果立即可见
                    if (player != null) {
                        sendContributionsTo(player);
                    }
                }
            });
        });

        // 管理端保存投稿奖励设置（NPC管理员或OP均可修改）
        ServerPlayNetworking.registerGlobalReceiver(SaveContributionRewardsPacket.TYPE, (payload, context) -> {
            context.server().execute(() -> {
                ServerPlayer editor = context.player();
                if (!(NpcAdminStorage.isAdmin(editor.getUUID()) || editor.hasPermissions(2))) {
                    editor.sendSystemMessage(Component.literal("§c无权限修改投稿奖励设置"));
                    return;
                }
                ContributionRewardStorage.setSettings(payload.settings());
                LOGGER.info("投稿奖励设置已保存：由 {} 修改", context.player().getName().getString());
                SyncContributionRewardsPacket sync = new SyncContributionRewardsPacket(ContributionRewardStorage.getSettings());
                for (ServerPlayer p : context.server().getPlayerList().getPlayers()) {
                    ServerPlayNetworking.send(p, sync);
                }
            });
        });
    }

    private static void sendContributionsTo(ServerPlayer player) {
        try {
            List<Contribution> all = ContributionStorage.loadAll();
            int remaining = ContributionStorage.getRemainingLikes(player.getUUID());
            List<String> likedIds = new ArrayList<>();
            for (Contribution c : all) {
                if (ContributionStorage.hasLiked(player.getUUID(), c.getId())) {
                    likedIds.add(c.getId().toString());
                }
            }
            ServerPlayNetworking.send(player, new SyncContributionsPacket(all, remaining, likedIds));
        } catch (Exception e) {
            LOGGER.error("Failed to sync contributions", e);
        }
    }
}
