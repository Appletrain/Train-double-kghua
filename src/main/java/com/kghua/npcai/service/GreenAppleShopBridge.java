package com.kghua.npcai.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.server.level.ServerPlayer;

import java.lang.reflect.Method;
import java.util.List;

/**
 * 绿苹果商店（1.1.48 才有的 {@code com.habitrain.lottery.daily.shop.DailyShopService}）的版本隔离层。
 *
 * 用户硬约束：服务器版本不支持商店时，网站**不得报错**，而是显示「需服务器升级抽奖模组」。
 * 所以这里的能力探测与调用失败一律走「不支持」降级，绝不抛异常给命令层。
 *
 * ★ 本类刻意**不引用任何 1.1.48 独有类型**（{@code DailyShopService} / {@code DailyTaskSnapshot$ShopRow}），
 * 全部经 {@link Class#forName} + {@link Method#invoke} 以 Object 处理：
 * 这样即使跑在 1.1.43 上，本类被加载/链接也毫无问题（字符串常量不触发类加载）。
 * 若哪天把 ShopRow 提到方法签名里，验证器会提前加载缺失的类 → NoSuchMethodError 从 tick 主线程冒出。
 */
public final class GreenAppleShopBridge {

    private static final String SERVICE = "com.habitrain.lottery.daily.shop.DailyShopService";

    /** true = 该服务器有商店（1.1.48+） */
    private static final boolean SUPPORTED = probe();
    private static final Method BUY = resolve("buy", ServerPlayer.class, String.class, int.class);
    private static final Method ROWS = resolve("rows", ServerPlayer.class);
    private static final Method OPEN = resolve("open");

    private GreenAppleShopBridge() {}

    private static boolean probe() {
        try {
            Class.forName(SERVICE, false, GreenAppleShopBridge.class.getClassLoader());
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static Method resolve(String name, Class<?>... params) {
        if (!SUPPORTED) return null;
        try {
            return Class.forName(SERVICE, false, GreenAppleShopBridge.class.getClassLoader())
                .getMethod(name, params);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 商店是否可用（探测失败或 buy 缺失都算不可用） */
    public static boolean supported() {
        return SUPPORTED && BUY != null && ROWS != null;
    }

    /** 探测失败的原因串（网站据此显示提示；不用作者自己的 lastError，避免调两个反射方法） */
    public static String reason() {
        return supported() ? "" : "NEED_SERVER_UPGRADE";
    }

    /** 商店功能是否已开启（{@code DailyShopService.open()}，跨天/管理员开关都反映在这里） */
    public static boolean open() {
        if (!supported() || OPEN == null) return false;
        try {
            Object v = OPEN.invoke(null);
            return v instanceof Boolean b && b;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 商店商品行：{@code DailyShopService.rows(player)} → `[{id,title,description,reward,kind,
     * price,limited,limitCount,limitDays,used,resetDay,owned}]`。
     *
     * 走 {@code rows(player)} 而不是 {@code snapshot().shop()}：前者是作者给界面用的正式入口，
     * 商店开关与跨天重置由它自己处理；后者要先把整个任务快照取出来，多一步且与任务页耦合。
     * 两者都只接受在线玩家（限购计数存在玩家身上），离线调用方须先给出「请先进入游戏」。
     */
    public static JsonArray rows(ServerPlayer player) {
        JsonArray rows = new JsonArray();
        if (!supported() || player == null) return rows;
        try {
            Object list = ROWS.invoke(null, player);
            if (!(list instanceof List<?> items)) return rows;
            for (Object row : items) {
                if (row == null) continue;
                rows.add(rowJson(row));
            }
        } catch (Throwable t) {
            // 版本漂移（字段改名等）→ 空列表；调用方按「暂无商品」显示，不抛
            return new JsonArray();
        }
        return rows;
    }

    /** 一行商品 → JSON（字段名与 ShopRow 的访问器一一对应） */
    private static JsonObject rowJson(Object row) throws ReflectiveOperationException {
        JsonObject o = new JsonObject();
        o.addProperty("id", str(row, "id"));
        o.addProperty("title", str(row, "title"));
        o.addProperty("description", str(row, "description"));
        o.addProperty("reward", str(row, "reward"));
        o.addProperty("kind", str(row, "kind"));
        o.addProperty("price", (int) row.getClass().getMethod("price").invoke(row));
        o.addProperty("limited", bool(row, "limited"));
        o.addProperty("limitCount", num(row, "limitCount"));
        o.addProperty("limitDays", num(row, "limitDays"));
        o.addProperty("used", num(row, "used"));
        o.addProperty("resetDay", num(row, "resetDay"));
        o.addProperty("owned", bool(row, "owned"));
        return o;
    }

    /**
     * 购买：转调 {@code DailyShopService.buy(player, itemId, expectedPrice)}，返回上游字符串返回码
     * （ok / unavailable / gone / price_changed / sold_out / insufficient / owned / broken / in_match / failed）。
     * 调用方负责把返回码映射成网站错误码与中文文案；本方法不抛。
     */
    public static String buy(ServerPlayer player, String itemId, int expectedPrice) {
        if (!supported()) {
            return "unavailable";
        }
        try {
            Object r = BUY.invoke(null, player, itemId, expectedPrice);
            return r == null ? "failed" : String.valueOf(r);
        } catch (Throwable t) {
            return "failed";
        }
    }

    private static String str(Object row, String accessor) {
        try {
            Object v = row.getClass().getMethod(accessor).invoke(row);
            return v == null ? "" : String.valueOf(v);
        } catch (Throwable t) {
            return "";
        }
    }

    private static int num(Object row, String accessor) {
        try {
            Object v = row.getClass().getMethod(accessor).invoke(row);
            return v instanceof Number n ? n.intValue() : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static boolean bool(Object row, String accessor) {
        try {
            Object v = row.getClass().getMethod(accessor).invoke(row);
            return v instanceof Boolean b && b;
        } catch (Throwable t) {
            return false;
        }
    }
}
