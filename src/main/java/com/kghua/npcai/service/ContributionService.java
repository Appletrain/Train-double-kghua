package com.kghua.npcai.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.kghua.npcai.NpcAiMod;
import com.kghua.npcai.data.Contribution;
import com.kghua.npcai.data.ContributionStorage;
import com.kghua.npcai.data.NpcAdminStorage;
import com.kghua.npcai.webbridge.OfflineUuid;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * 投稿服务（网站 contrib.* 与游戏内投稿互通）：
 * - 浏览：仅已发布 + 当期（10-08 免审改版：提交即发布，approved 字段语义=已发布）
 * - 提交/点赞：校验规则与 SubmitContributionPacket / LikeContributionPacket 完全一致
 * - 审核路径保留（兼容 ApproveContributionPacket）：10-08 起不再产生任何奖励，
 *   仅改归属期/驳回删除；奖励=每期各分区点赞前三名固定 K币（NpcAiMod.settleContributionPeriod 结算）
 */
public final class ContributionService {

    private ContributionService() {}

    /** 浏览：仅已发布 + 当期 + 点赞状态（与 sendContributionsTo 的口径一致，前端过滤） */
    public static JsonObject list(MinecraftServer server, String gameId) {
        UUID uuid = OfflineUuid.of(gameId);
        List<Contribution> all = ContributionStorage.loadAll();
        int currentPeriod = Contribution.getCurrentPeriod();

        JsonArray arr = new JsonArray();
        for (Contribution c : all) {
            if (!c.isApproved()) continue;
            if (c.getPeriod() != currentPeriod) continue;
            JsonObject o = contributionJson(c);
            o.addProperty("liked", ContributionStorage.hasLiked(uuid, c.getId()));
            arr.add(o);
        }

        JsonObject r = new JsonObject();
        r.addProperty("currentPeriod", currentPeriod);
        r.addProperty("periodEndAt", Contribution.getPeriodEndAt(currentPeriod));
        r.addProperty("remainingLikes", ContributionStorage.getRemainingLikes(uuid));
        r.addProperty("dailyLikeLimit", ContributionStorage.DAILY_LIKE_LIMIT);
        r.addProperty("maxSubmissions", ContributionStorage.MAX_SUBMISSIONS_PER_PERIOD);
        r.addProperty("mySubmissions",
            ContributionStorage.countSubmissions(uuid, currentPeriod));
        r.add("contributions", arr);
        return r;
    }

    /** 我的投稿：该玩家全部投稿（含未发布/历史期），管理端可看全部 */
    public static JsonObject mine(MinecraftServer server, String gameId) {
        UUID uuid = OfflineUuid.of(gameId);
        JsonArray arr = new JsonArray();
        for (Contribution c : ContributionStorage.loadAll()) {
            if (c.getAuthorId() != null && c.getAuthorId().equals(uuid)) {
                arr.add(contributionJson(c));
            }
        }
        JsonObject r = new JsonObject();
        r.add("contributions", arr);
        return r;
    }

    /** 提交（校验与 SubmitContributionPacket 完全一致） */
    public static JsonObject submit(MinecraftServer server, String gameId, String type, String title,
            String shortDesc, String description, String shop, String background, String faction)
        throws WebException {
        String t = title == null ? "" : title.trim();
        if (t.isEmpty()) {
            throw new WebException("E_VALIDATION", "投稿标题不能为空");
        }
        if (!Contribution.TYPE_ROLE.equals(type) && !Contribution.TYPE_MODIFIER.equals(type)) {
            throw new WebException("E_VALIDATION", "投稿类型无效");
        }
        String f = faction == null ? "" : faction.trim();
        if (Contribution.TYPE_ROLE.equals(type) && !Arrays.asList(Contribution.FACTIONS).contains(f)) {
            throw new WebException("E_VALIDATION", "请选择阵营");
        }
        UUID uuid = OfflineUuid.of(gameId);
        if (ContributionStorage.countSubmissions(uuid, Contribution.getCurrentPeriod())
            >= ContributionStorage.MAX_SUBMISSIONS_PER_PERIOD) {
            throw new WebException("E_VALIDATION",
                "本期两个分区合计最多投稿" + ContributionStorage.MAX_SUBMISSIONS_PER_PERIOD + "个内容");
        }

        Contribution c = new Contribution(UUID.randomUUID());
        c.setType(type);
        c.setTitle(t);
        c.setShortDesc(shortDesc == null ? "" : shortDesc.trim());
        c.setDescription(description == null ? "" : description.trim());
        c.setShop(shop == null ? "" : shop.trim());
        c.setBackground(background == null ? "" : background.trim());
        c.setFaction(f);
        c.setAuthorName(gameId);
        c.setAuthorId(uuid);
        c.setCreatedAt(System.currentTimeMillis());
        c.setPeriod(Contribution.getCurrentPeriod());
        c.setApproved(true); // 10-08 免审改版：提交即发布，无需审核
        ContributionStorage.save(c);

        JsonObject r = new JsonObject();
        r.addProperty("submitted", true);
        r.addProperty("id", c.getId().toString());
        return r;
    }

    /** 点赞/取消点赞（校验与 LikeContributionPacket 完全一致：禁自赞、每日上限） */
    public static JsonObject like(MinecraftServer server, String gameId, UUID contributionId)
        throws WebException {
        UUID uuid = OfflineUuid.of(gameId);
        Contribution likeTarget = ContributionStorage.get(contributionId);
        if (likeTarget != null && likeTarget.getAuthorId() != null
            && likeTarget.getAuthorId().equals(uuid)) {
            throw new WebException("E_VALIDATION", "不能给自己的投稿点赞");
        }
        Boolean result = ContributionStorage.toggleLike(uuid, contributionId);
        if (result == null) {
            throw new WebException("E_VALIDATION", "投稿不存在或今日点赞次数已用完");
        }
        JsonObject r = new JsonObject();
        r.addProperty("liked", result);
        r.addProperty("remainingLikes", ContributionStorage.getRemainingLikes(uuid));
        r.addProperty("likes", likeTarget == null ? 0 : likeTarget.getLikes());
        return r;
    }

    /** 管理端审核（路径保留；10-08 免审改版后不再发放奖励，仅改状态/归属期/驳回删除） */
    public static JsonObject approve(MinecraftServer server, String adminName, UUID contributionId, boolean approved)
        throws WebException {
        if (!NpcAdminStorage.isAdmin(OfflineUuid.of(adminName))) {
            throw new WebException("E_PERMISSION", "无权限");
        }
        Contribution c = ContributionStorage.get(contributionId);
        if (c == null) {
            throw new WebException("E_NOT_FOUND", "投稿不存在");
        }
        if (c.isApproved()) {
            throw new WebException("E_VALIDATION", "该投稿已审核通过");
        }

        if (approved) {
            c.setApproved(true);
            c.setPeriod(Contribution.getCurrentPeriod()); // 作品归属期数 = 审核通过当期
            ContributionStorage.save(c);
            // 10-08 免审改版：审核路径不再发放任何奖励（奖励=每期各分区点赞前三名固定 K币，期未统一结算发邮件）
        } else {
            // 驳回：删除作品 + 发送驳回邮件（无奖励）
            if (!NpcAiMod.sendRewardMail(server, c.getAuthorId(), c.getAuthorName(), "投稿驳回！",
                    "您的投稿由于特殊原因没有通过审核，无法领取投稿奖励。", 0,
                    "contribution-rejected:" + c.getId())) {
                throw new WebException("E_INTERNAL", "驳回通知未能持久保存，投稿已保留，请用原操作重试");
            }
            ContributionStorage.delete(c.getId());
        }
        JsonObject r = new JsonObject();
        r.addProperty("processed", true);
        r.addProperty("approved", approved);
        return r;
    }

    /** 管理端未发布列表（兼容保留：网站已不再调用，新→旧） */
    public static JsonObject pending(MinecraftServer server, String gameId) throws WebException {
        if (!NpcAdminStorage.isAdmin(OfflineUuid.of(gameId))) {
            throw new WebException("E_PERMISSION", "无权限");
        }
        JsonArray arr = new JsonArray();
        List<Contribution> all = new ArrayList<>(ContributionStorage.loadAll());
        all.sort((a, b) -> Long.compare(b.getCreatedAt(), a.getCreatedAt()));
        for (Contribution c : all) {
            if (!c.isApproved()) {
                arr.add(contributionJson(c));
            }
        }
        JsonObject r = new JsonObject();
        r.add("contributions", arr);
        return r;
    }

    /** 管理端导出单个投稿（格式与 ContributionStorage.exportToMarkdownText 一致） */
    public static JsonObject export(MinecraftServer server, String gameId, UUID contributionId)
        throws WebException {
        if (!NpcAdminStorage.isAdmin(OfflineUuid.of(gameId))) {
            throw new WebException("E_PERMISSION", "无权限");
        }
        Contribution c = ContributionStorage.get(contributionId);
        if (c == null) {
            throw new WebException("E_NOT_FOUND", "投稿不存在");
        }
        String[] result = ContributionStorage.exportToMarkdownText(c);
        JsonObject r = new JsonObject();
        r.addProperty("fileName", result[0]);
        r.addProperty("content", result[1]);
        return r;
    }

    /**
     * 公开：往期回顾（11-11 用户需求 2）——每个<b>已结束</b>期数的每个分区（角色 / 修饰符）
     * 点赞前三名。排名口径与 {@code NpcAiMod.settleContributionPeriod} 完全一致
     * （点赞降序、同赞投稿更早者在前），所以展示的名次就是当时结算发奖的名次。
     *
     * <p>只读、无权限；不含当期（当期在「浏览」里）。历史期的点赞已被
     * {@link ContributionStorage#toggleLike} 锁死（只能给当前期点赞），名次不会漂移。
     *
     * <p>网站「往期回顾」的点赞是<b>网站自己的表</b>，与这里返回的 {@code likes}
     * （当期获胜点赞）无关；本命令只负责给名次，不改任何数据。
     */
    public static JsonObject archive(MinecraftServer server) {
        int current = Contribution.getCurrentPeriod();
        List<Contribution> all = new ArrayList<>(ContributionStorage.loadAll());
        JsonArray entries = new JsonArray();
        for (String type : Contribution.TYPES) {
            java.util.Map<Integer, List<Contribution>> byPeriod =
                new java.util.TreeMap<>(java.util.Comparator.reverseOrder());
            for (Contribution c : all) {
                if (!c.isApproved()) continue;
                if (c.getPeriod() >= current) continue;      // 只回顾已结束的期
                if (!type.equals(c.getType())) continue;
                byPeriod.computeIfAbsent(c.getPeriod(), k -> new ArrayList<>()).add(c);
            }
            for (java.util.Map.Entry<Integer, List<Contribution>> e : byPeriod.entrySet()) {
                List<Contribution> list = e.getValue();
                list.sort(java.util.Comparator.comparingInt(Contribution::getLikes).reversed()
                    .thenComparingLong(Contribution::getCreatedAt));
                for (int i = 0; i < 3 && i < list.size(); i++) {
                    JsonObject o = contributionJson(list.get(i));
                    o.addProperty("rank", i + 1);
                    entries.add(o);
                }
            }
        }
        JsonObject r = new JsonObject();
        r.addProperty("currentPeriod", current);
        r.add("entries", entries);
        return r;
    }

    /** 管理端往期投稿（已发布，新→旧；period 可选过滤），附已使用期数列表（降序） */
    public static JsonObject history(MinecraftServer server, String gameId, Integer period) throws WebException {
        if (!NpcAdminStorage.isAdmin(OfflineUuid.of(gameId))) {
            throw new WebException("E_PERMISSION", "无权限");
        }
        List<Contribution> all = new ArrayList<>(ContributionStorage.loadAll());
        all.sort((a, b) -> Long.compare(b.getCreatedAt(), a.getCreatedAt()));
        java.util.TreeSet<Integer> periods = new java.util.TreeSet<>(java.util.Collections.reverseOrder());
        JsonArray arr = new JsonArray();
        for (Contribution c : all) {
            if (!c.isApproved()) continue;
            if (period != null && c.getPeriod() != period) continue;
            arr.add(contributionJson(c));
            periods.add(c.getPeriod());
        }
        JsonObject r = new JsonObject();
        r.add("contributions", arr);
        JsonArray periodArr = new JsonArray();
        for (int p : periods) periodArr.add(p);
        r.add("periods", periodArr);
        return r;
    }

    // ---------- 工具 ----------

    private static JsonObject contributionJson(Contribution c) {
        JsonObject o = new JsonObject();
        o.addProperty("id", c.getId().toString());
        o.addProperty("type", c.getType());
        o.addProperty("title", c.getTitle());
        o.addProperty("shortDesc", c.getShortDesc());
        o.addProperty("description", c.getDescription());
        o.addProperty("shop", c.getShop());
        o.addProperty("background", c.getBackground());
        o.addProperty("faction", c.getFaction());
        o.addProperty("authorName", c.getAuthorName());
        o.addProperty("createdAt", c.getCreatedAt());
        o.addProperty("likes", c.getLikes());
        o.addProperty("period", c.getPeriod());
        o.addProperty("approved", c.isApproved());
        return o;
    }
}
