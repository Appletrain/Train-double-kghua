package com.cowboymod.crate;

import com.habitrain.lottery.api.bridge.CrateConfigurationApi;
import com.cowboymod.CowboyMod;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * 「让某件皮肤在开箱里跟随另一件皮肤」的通用引擎（3.4.78 从 {@code YuebingCratePool} 抽出）。
 *
 * <p>规则：扫描开箱配置里的**每一个启用箱子**，凡是 {@code skinWeights} 里有参考皮肤
 * （默认 {@code grenade/black_hole} 事件视界）且权重 &gt; 0 的，就给该箱补一条本皮肤，
 * 权重默认与参考一致。参考皮肤不在的箱子一律不碰。
 *
 * <p><b>为什么需要这一步</b>：{@code customPool} 在 schema 5 里固定为 {@code true}，
 * {@code CrateService.eligibleSkins} 只认池里**显式配置且权重为正**的条目 —— 皮肤注册进
 * {@code HabiSkinApi} 只是让它出现在「添加奖励」目录里，不会自动进入任何箱子。
 *
 * <p><b>为什么动态找箱</b>：不同存档的箱子内容不一样，写死箱子 ID 会在别的存档里加错地方。
 *
 * <p><b>只做一次</b>：成功补完之后会在各自的配置文件里写 {@code "applied": true}，
 * 之后每次开服**直接跳过**，不读开箱配置、不扫描、不打日志。需要重跑时用
 * {@code /cowboy cratepool apply}（手动命令不受 applied 限制）。没找到参考皮肤的存档不会写
 * applied，但也只在真正改动或出错时才打日志，其余情况静默。
 *
 * <p><b>时序坑</b>：{@code CrateService} 的 {@code state} 只在它自己的 {@code SERVER_STARTED}
 * 里从 world 读盘。Fabric 监听器按注册顺序分发，我们的监听器可能排在它前面 —— 那样拿到的
 * {@code configJson()} 会是内存里的默认空表，再 apply 回去就会把世界配置写坏。因此这里把动作
 * post 到服务端主线程队列（{@code server.execute}），它在整个世界启动完成后的第一 tick 才执行，
 * 一定晚于所有 {@code SERVER_STARTED} 监听器。
 *
 * <p><b>只补不删</b>：只有目标箱子里没有本皮肤时才写入；键已存在（哪怕权重 0，
 * 即上游 GUI 的「停用条目」）就不动，重启不会覆盖操作者的手动调整。
 *
 * <p>每个规则一份独立配置文件（玥饼沿用 {@code western_cowboy-cratepool.json}，新皮肤另起名字），
 * 这样各条规则的 {@code applied} 互不影响 —— 老规则已经 applied=true 时，新规则照样会跑一次。
 */
public final class FollowRefCratePool {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    /** 手动权重上限（与上游 MAX_WEIGHT 同量级，防手改配置写坏） */
    private static final int MAX_WEIGHT = 1_000_000_000;

    /** 日志前缀（如 {@code yuebing}） */
    private final String tag;
    /** 中文名（如 {@code 玥饼}），只在日志/命令里用 */
    private final String label;
    /** 要补进去的皮肤条目，上游口径 {@code type/id}（如 {@code grenade/yuebing}） */
    private final String skinKey;
    /** 跟随的参考皮肤条目（如 {@code grenade/black_hole}） */
    private final String referenceKey;
    /** 配置文件文件名（位于 {@code config/}） */
    private final String fileName;
    /** 本皮肤是否已成功注册（未注册时整条规则跳过） */
    private final BooleanSupplier available;

    private boolean registered;

    /**
     * @param tag          日志前缀
     * @param label        中文名
     * @param skinKey      要补的皮肤条目 {@code type/id}
     * @param referenceKey 跟随的参考皮肤条目 {@code type/id}
     * @param fileName     config/ 下的配置文件名
     * @param available    本皮肤是否已注册（未注册时 ensure 直接返回错误、不碰箱子）
     */
    public FollowRefCratePool(String tag, String label, String skinKey, String referenceKey,
                              String fileName, BooleanSupplier available) {
        this.tag = tag;
        this.label = label;
        this.skinKey = skinKey;
        this.referenceKey = referenceKey;
        this.fileName = fileName;
        this.available = available;
    }

    public String skinKey() {
        return skinKey;
    }

    public String referenceKey() {
        return referenceKey;
    }

    public String label() {
        return label;
    }

    public Path configFile() {
        return FabricLoader.getInstance().getConfigDir().resolve(fileName);
    }

    /** 注册开服钩子（幂等，重复调用只生效一次）。 */
    public void register() {
        if (registered) return;
        registered = true;
        ServerLifecycleEvents.SERVER_STARTED.register(this::onServerStarted);
    }

    private void onServerStarted(MinecraftServer server) {
        // 延后到主线程队列：见类注释「时序坑」。
        server.execute(() -> {
            try {
                Result result = ensure(false);
                if (result.settled()) markApplied();
                // 只有真的写入了才打一行；「已应用过 / 无需改动 / 没有参考皮肤」全部静默。
                if (result.changed()) {
                    CowboyMod.LOGGER.info("[{}] 开箱池：{}", tag, result.message());
                } else if (result.error()) {
                    CowboyMod.LOGGER.warn("[{}] 开箱池：{}", tag, result.message());
                }
            } catch (Throwable t) {
                CowboyMod.LOGGER.warn("[{}] 开箱池写入失败（下次启动会重试）", tag, t);
            }
        });
    }

    /**
     * 扫描全部箱子，把本皮肤补进「有参考皮肤」的那些（幂等：键已存在就不动）。
     *
     * @param force 手动命令用：忽略配置里的 {@code applied}，强制重新扫描
     */
    public Result ensure(boolean force) {
        if (!available.getAsBoolean()) return Result.error(label + "皮肤未注册，跳过");

        Settings settings;
        try {
            settings = loadSettings();
        } catch (Throwable t) {
            return Result.error("配置文件 " + fileName + " 读取失败，跳过：" + t.getMessage());
        }
        if (!settings.enabled()) {
            return Result.noop("已在 " + fileName + " 里停用，跳过");
        }
        if (!force && settings.applied()) {
            return Result.noop("已应用过（applied=true），跳过；需要重跑用 /cowboy cratepool apply");
        }
        if (skinKey.equals(settings.reference())) {
            return Result.noop("配置的参考皮肤就是" + label + "自己，跳过");
        }

        JsonObject root;
        JsonObject crates;
        try {
            JsonElement parsed = JsonParser.parseString(CrateConfigurationApi.service().configJson());
            if (!parsed.isJsonObject()) return Result.error("开箱配置格式异常，跳过");
            root = parsed.getAsJsonObject();
            JsonElement cratesEl = root.get("crates");
            if (cratesEl == null || !cratesEl.isJsonObject()) {
                return Result.error("开箱配置里没有 crates（可能尚未加载完成），跳过");
            }
            crates = cratesEl.getAsJsonObject();
        } catch (Throwable t) {
            return Result.error("读取开箱配置失败，跳过：" + t.getMessage());
        }

        List<String> added = new ArrayList<>();
        List<String> kept = new ArrayList<>();
        List<String> followed = new ArrayList<>();
        List<String> disabled = new ArrayList<>();
        boolean complete = true;
        for (var entry : crates.entrySet()) {
            String crateId = entry.getKey();
            JsonElement poolEl = entry.getValue();
            if (poolEl == null || !poolEl.isJsonObject()) continue;
            JsonObject pool = poolEl.getAsJsonObject();
            JsonElement enabledEl = pool.get("enabled");
            if (enabledEl != null && enabledEl.isJsonPrimitive()
                    && enabledEl.getAsJsonPrimitive().isBoolean() && !enabledEl.getAsBoolean()) {
                // 停用的箱子保持原样（用户提到过一个「禁用的箱子」）；仍记录它是否含参考皮肤，便于排查。
                if (referenceWeight(pool) > 0) disabled.add(crateId);
                continue;
            }
            int reference = referenceWeight(pool);
            if (reference <= 0) continue; // 这个箱子里没有参考皮肤 → 不碰
            followed.add(crateId);
            JsonObject weights = pool.has("skinWeights") && pool.get("skinWeights").isJsonObject()
                    ? pool.getAsJsonObject("skinWeights") : null;
            if (weights == null) {
                weights = new JsonObject();
                pool.add("skinWeights", weights);
            }
            JsonElement existing = weights.get(skinKey);
            if (existing != null) {
                kept.add(crateId + "=" + (isNumber(existing) ? existing.getAsInt() : "非数字"));
                continue;
            }
            int weight = settings.weight() > 0 ? settings.weight() : reference;
            weights.addProperty(skinKey, weight);
            added.add(crateId + "=" + weight);
            complete = false;
        }

        String context = followed.isEmpty()
                ? "没有任何箱子含 " + settings.reference()
                : "含 " + settings.reference() + " 的箱子：" + String.join("、", followed);
        if (!disabled.isEmpty()) context += "（停用箱 " + String.join("、", disabled) + " 未改）";

        if (added.isEmpty()) {
            // 没有可补的：如果确实找到过参考皮肤且都已包含，就算“已达成”，可以停掉后续扫描。
            boolean settled = !followed.isEmpty() && complete;
            String message = "无需改动（" + context + (kept.isEmpty() ? "" : "；已有 " + String.join("、", kept)) + "）";
            return new Result(false, settled, false, message);
        }

        boolean ok = CrateConfigurationApi.service().applyConfigJson(root.toString());
        if (!ok) {
            return Result.error("写入失败（" + CrateConfigurationApi.service().configError() + "），下次启动重试；" + context);
        }
        String message = "已加入 " + skinKey + " → " + String.join("、", added)
                + (kept.isEmpty() ? "" : "；已有 " + String.join("、", kept))
                + "；" + context;
        return new Result(true, true, false, message);
    }

    /** {@code /cowboy cratepool}：只读，逐箱报告参考皮肤与本皮肤的权重。 */
    public String describe() {
        if (!available.getAsBoolean()) return label + "皮肤未注册";
        Settings settings;
        try {
            settings = loadSettings();
        } catch (Throwable t) {
            return "配置文件读取失败：" + t.getMessage();
        }
        StringBuilder out = new StringBuilder();
        out.append(settings.enabled() ? "跟随开" : "跟随关");
        out.append("，参考=").append(settings.reference());
        out.append("，权重=").append(settings.weight() > 0 ? String.valueOf(settings.weight()) : "跟随参考");
        out.append("，已应用=").append(settings.applied() ? "是（启动不再扫描）" : "否");
        try {
            JsonElement parsed = JsonParser.parseString(CrateConfigurationApi.service().configJson());
            JsonObject root = parsed.getAsJsonObject();
            JsonElement cratesEl = root.get("crates");
            if (cratesEl == null || !cratesEl.isJsonObject()) return out + "；开箱配置尚未加载";
            JsonObject crates = cratesEl.getAsJsonObject();
            for (var entry : crates.entrySet()) {
                String crateId = entry.getKey();
                JsonElement poolEl = entry.getValue();
                if (poolEl == null || !poolEl.isJsonObject()) continue;
                JsonObject pool = poolEl.getAsJsonObject();
                JsonElement enabledEl = pool.get("enabled");
                boolean enabled = enabledEl == null || !enabledEl.isJsonPrimitive() || enabledEl.getAsBoolean();
                int reference = referenceWeight(pool);
                JsonObject weights = pool.has("skinWeights") && pool.get("skinWeights").isJsonObject()
                        ? pool.getAsJsonObject("skinWeights") : new JsonObject();
                JsonElement mine = weights.get(skinKey);
                out.append("；").append(crateId);
                out.append(enabled ? " 启用" : " 停用");
                out.append("，参考=").append(reference > 0 ? String.valueOf(reference) : "无");
                out.append("，").append(label).append("=").append(mine == null ? "不在池中"
                        : (isNumber(mine) ? String.valueOf(mine.getAsInt()) : "非数字"));
                if (reference > 0 && mine != null && isNumber(mine) && mine.getAsInt() > 0) {
                    long total = positiveTotal(weights);
                    if (total > 0) {
                        out.append(String.format("（单抽 %.2f%%）", mine.getAsInt() * 100.0 / total));
                    }
                }
            }
        } catch (Throwable t) {
            out.append("；读取失败：").append(t.getMessage());
        }
        return out.toString();
    }

    /** 把 {@code applied: true} 写回配置，之后开服不再扫描（手动 apply 仍可强制）。 */
    private void markApplied() {
        try {
            Settings settings = loadSettings();
            if (settings.applied()) return;
            JsonObject obj = new JsonObject();
            obj.addProperty("enabled", settings.enabled());
            obj.addProperty("reference", settings.reference());
            obj.addProperty("weight", settings.weight());
            obj.addProperty("applied", true);
            Path file = configFile();
            Files.createDirectories(file.getParent());
            Files.writeString(file, GSON.toJson(obj) + System.lineSeparator(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            CowboyMod.LOGGER.warn("[{}] 无法写回 {}（不影响已写入的箱子池）", tag, configFile(), t);
        }
    }

    private int referenceWeight(JsonObject pool) {
        JsonElement weightsEl = pool.get("skinWeights");
        if (weightsEl == null || !weightsEl.isJsonObject()) return 0;
        JsonElement reference = weightsEl.getAsJsonObject().get(referenceKey);
        return isNumber(reference) && reference.getAsInt() > 0 ? reference.getAsInt() : 0;
    }

    private static long positiveTotal(JsonObject weights) {
        long total = 0;
        for (var entry : weights.entrySet()) {
            if (isNumber(entry.getValue())) {
                int w = entry.getValue().getAsInt();
                if (w > 0) total += w;
            }
        }
        return total;
    }

    private static boolean isNumber(JsonElement element) {
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber();
    }

    /**
     * @param changed  本次是否真的写入了箱子池
     * @param settled  目标状态是否已达成（可以标记 applied、以后不再扫描）
     * @param error    是否出错（自动路径会打一条 WARN）
     */
    public record Result(boolean changed, boolean settled, boolean error, String message) {
        static Result noop(String message) { return new Result(false, false, false, message); }
        static Result error(String message) { return new Result(false, false, true, message); }
    }

    /**
     * config/&lt;fileName&gt;。缺文件时写一份默认配置，方便操作者发现与修改。
     * <p>字段：{@code enabled} 跟随开关；{@code reference} 参考皮肤（默认事件视界）；
     * {@code weight} 0 = 跟随参考权重，&gt;0 = 固定权重；{@code applied} 自动补池是否已做过。
     */
    private record Settings(boolean enabled, String reference, int weight, boolean applied) {}

    /** 读配置；缺文件时写一份默认配置，方便操作者发现与修改。 */
    private Settings loadSettings() throws IOException {
        Path file = configFile();
        if (!Files.exists(file)) {
            writeDefaultSettings();
            return new Settings(true, referenceKey, 0, false);
        }
        String raw = Files.readString(file, StandardCharsets.UTF_8);
        JsonElement parsed = JsonParser.parseString(raw);
        if (!parsed.isJsonObject()) throw new IOException("顶层不是 JSON 对象");
        JsonObject obj = parsed.getAsJsonObject();

        JsonElement enabledEl = obj.get("enabled");
        boolean enabled = enabledEl == null || !enabledEl.isJsonPrimitive() || enabledEl.getAsBoolean();

        String reference = referenceKey;
        JsonElement referenceEl = obj.get("reference");
        if (referenceEl != null && referenceEl.isJsonPrimitive()
                && referenceEl.getAsJsonPrimitive().isString()) {
            String rawReference = referenceEl.getAsString().trim();
            if (!rawReference.isEmpty()) reference = rawReference;
        }

        int weight = 0; // 0 = 跟随参考皮肤权重
        JsonElement weightEl = obj.get("weight");
        if (weightEl != null && weightEl.isJsonPrimitive() && weightEl.getAsJsonPrimitive().isNumber()) {
            weight = Math.max(0, Math.min(MAX_WEIGHT, weightEl.getAsInt()));
        }

        JsonElement appliedEl = obj.get("applied");
        boolean applied = appliedEl != null && appliedEl.isJsonPrimitive()
                && appliedEl.getAsJsonPrimitive().isBoolean() && appliedEl.getAsBoolean();

        return new Settings(enabled, reference, weight, applied);
    }

    private void writeDefaultSettings() throws IOException {
        JsonObject obj = new JsonObject();
        obj.addProperty("enabled", true);
        obj.addProperty("reference", referenceKey);
        obj.addProperty("weight", 0);
        obj.addProperty("applied", false);
        Path file = configFile();
        Files.createDirectories(file.getParent());
        Files.writeString(file, GSON.toJson(obj) + System.lineSeparator(), StandardCharsets.UTF_8);
        CowboyMod.LOGGER.info("[{}] 已生成开箱池配置 {}", tag, file);
    }
}
