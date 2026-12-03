package com.kghua.npcai.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.habitrain.lottery.daily.DailyTaskSnapshot;

import java.lang.reflect.Method;
import java.util.List;

/**
 * 每日任务「获取途径」（{@code DailyTaskSnapshot.sources()}）的版本隔离层。
 *
 * 背景（09-29 逐类 javap diff，1.1.43 vs 1.1.48）：{@code DailyTaskSnapshot} 两版**互相不兼容**——
 * 1.1.43 是 {@code (…, tasks, sources)}，1.1.48 是 {@code (…, tasks, shopOpen, shop)}；
 * {@code sources()} 在 1.1.48 已不存在，{@code shopOpen()/shop()} 在 1.1.43 不存在。
 * 我们的编译基线是 1.1.43（= 当前生产版），所以 1.1.43 的成员可以静态引用，
 * 但**必须**确认它在 1.1.48 上不会被调用——这就是本类存在的唯一理由。
 *
 * 实现要点：本类**不出现任何 1.1.48 独有类型**（那些在 {@link GreenAppleShopBridge}），
 * 且 {@code sources()} 走反射探测。因此本类在 1.1.43 与 1.1.48 上都能安全加载
 * （类加载是惰性的：探测失败的版本永远不会解析到缺失的方法）。
 */
public final class DailySourcesBridge {

    /** sources() 的句柄；null = 该版本没有（1.1.48） */
    private static final Method SOURCES = resolve("sources");

    private DailySourcesBridge() {}

    private static Method resolve(String name) {
        try {
            Method m = DailyTaskSnapshot.class.getMethod(name);
            return m;
        } catch (Throwable t) {
            return null; // 1.1.48：已换成商店页，属预期降级，不是错误
        }
    }

    /** 该版本是否还提供「获取途径」 */
    public static boolean supported() {
        return SOURCES != null;
    }

    /** 读获取途径（不支持的空数组）；逐行 {category,title,detail} */
    public static JsonArray read(Object snapshot) {
        JsonArray out = new JsonArray();
        if (SOURCES == null || !(snapshot instanceof DailyTaskSnapshot snap)) {
            return out;
        }
        try {
            Object rows = SOURCES.invoke(snap);
            if (!(rows instanceof List<?> list)) {
                return out;
            }
            for (Object row : list) {
                if (row == null) continue;
                JsonObject o = new JsonObject();
                o.addProperty("category", str(row, "category"));
                o.addProperty("title", str(row, "title"));
                o.addProperty("detail", str(row, "detail"));
                out.add(o);
            }
        } catch (Throwable t) {
            // 反射失败（版本漂移）→ 静默空数组：任务列表本身仍可用，不该整页报错
            return new JsonArray();
        }
        return out;
    }

    private static String str(Object row, String accessor) {
        try {
            Object v = row.getClass().getMethod(accessor).invoke(row);
            return v == null ? "" : String.valueOf(v);
        } catch (Throwable t) {
            return "";
        }
    }
}
