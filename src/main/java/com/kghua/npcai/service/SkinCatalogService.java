package com.kghua.npcai.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.habitrain.lottery.api.skin.HabiSkinApi;
import com.habitrain.lottery.api.skin.SkinDefinition;
import com.kghua.npcai.NpcAiLog;
import net.minecraft.server.MinecraftServer;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;

/**
 * 皮肤目录（网站 skins.catalog）：由内容包运行时注册表直接驱动的**权威清单**。
 *
 * 3.0.0（09-29）为什么必须有这个命令：换血前网站把「5 种类型 + 一张静态名字表」硬编码在前端，
 * 皮肤是 SRE 时代的固定集合；换血后皮肤由内容包（pifu 586 图 + habitrain_skins 24 图）在运行时注册，
 * 网站不可能再猜。于是改由 mod 上报：类型、每条皮肤、品质、颜色、中文名一次给全。
 *
 * 词汇表约定（全站统一，贯穿 mod 与网站）：**一律用 wire 类型**（revolver → gun）。
 * 理由：网站上已经有 300+ 张以 {@code gun_<id>.png} 命名的图标与一批历史挂牌数据，
 * 改用 revolver 会一次性废掉它们；wire↔canonical 的换算只在 mod 内部（{@link LangDict}）做。
 *
 * 顺序：类型按固定顺序（刀/枪/棒/雷/帽）再排未知类型，皮肤 id 字典序——保证网站每次拿到的顺序稳定
 * （前端直接渲染，不该出现刷新一次换个排法）。
 */
public final class SkinCatalogService {

    /** 类型展示顺序（与游戏内衣柜一致）：刀 → 枪 → 棒 → 雷 → 帽，其后是上游将来新增的类型 */
    private static final List<String> TYPE_ORDER = List.of("knife", "gun", "bat", "grenade", "hat");

    private SkinCatalogService() {}

    /**
     * 全量目录：{types:[{id,label,count}], items:[{type,id,name,desc,quality,color}]}。
     * 注册表未就绪/为空 → 空目录（网站显示「暂无皮肤」而不是报错）。
     */
    public static JsonObject catalog(MinecraftServer server) {
        JsonObject r = new JsonObject();
        JsonArray types = new JsonArray();
        JsonArray items = new JsonArray();
        r.add("types", types);
        r.add("items", items);

        List<SkinDefinition> all;
        try {
            all = HabiSkinApi.registrations();
        } catch (Throwable t) {
            NpcAiLog.LOGGER.warn("[skins] 读取皮肤注册表失败: {}", t.toString());
            return r;
        }
        if (all == null || all.isEmpty()) {
            return r;
        }

        // 先按 wire 类型归组（TreeMap 保证 id 字典序），再按 TYPE_ORDER 输出类型块
        TreeMap<String, JsonArray> byType = new TreeMap<>();
        Set<String> seen = new LinkedHashSet<>();
        for (SkinDefinition d : all) {
            if (d == null) continue;
            String id = d.id();
            if (id == null || id.isBlank()) continue;
            String type = LangDict.wire(LangDict.canonical(d.type()));
            if (type.isEmpty()) continue;
            if (!seen.add(type + "/" + id)) continue; // 同一条重复注册（内容包重载）只算一次

            JsonObject o = new JsonObject();
            o.addProperty("type", type);
            o.addProperty("id", id);
            o.addProperty("name", LangDict.skinName(server, type, id));
            String desc = LangDict.skinDesc(server, type, id);
            if (desc != null && !desc.isBlank()) o.addProperty("desc", desc);
            String q = d.quality() == null ? "" : d.quality().id();
            o.addProperty("quality", q);
            if (d.quality() != null) o.addProperty("qualityLabel", LangDict.qualityLabel(server, q));
            o.addProperty("color", d.color());
            byType.computeIfAbsent(type, k -> new JsonArray()).add(o);
        }

        // 类型块顺序：已知类型按固定顺序在前，其余（上游以后新增）按字典序接在后面
        Set<String> emitted = new LinkedHashSet<>();
        for (String t : TYPE_ORDER) {
            if (byType.containsKey(t)) {
                emitted.add(t);
            }
        }
        emitted.addAll(byType.keySet());

        for (String t : emitted) {
            JsonArray arr = byType.get(t);
            if (arr == null) continue;
            JsonObject tObj = new JsonObject();
            tObj.addProperty("id", t);
            tObj.addProperty("label", LangDict.typeLabel(server, t));
            tObj.addProperty("count", arr.size());
            types.add(tObj);
            for (var el : arr) {
                items.add(el);
            }
        }
        return r;
    }

    /** 类型清单（canonical 形式，来自上游注册表）；异常 → 空集 */
    public static Set<String> canonicalTypes() {
        try {
            Set<String> t = HabiSkinApi.types();
            return t == null ? Set.of() : t;
        } catch (Throwable e) {
            return Set.of();
        }
    }
}
