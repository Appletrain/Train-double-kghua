package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonObject;
import com.google.gson.JsonElement;
import com.kghua.npcai.service.ShopService;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.HandlerUtil;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

/**
 * 绿苹果商店（网站终端「商店」页签）：
 * - {@code shop.list}：商品行 + 余额 + 已拥有/售罄/余额不足的预判（离线只回 supported/open/balance）
 * - {@code shop.buy}：购买，**必须在线**
 *
 * 商店是抽奖模组 1.1.48 才有的模块。服务器还是 1.1.43 时 list 照常返回
 * （supported=false + reason=NEED_SERVER_UPGRADE，前端整页签渲染成一句升级提示），
 * 只有真的点「购买」才抛 E_UNSUPPORTED —— 用户硬约束是「不支持时网站不得报错」。
 */
public class ShopHandler implements CommandDispatcher.Handler {

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        String gameId = HandlerUtil.requireGameId(args);
        return switch (cmd) {
            case "shop.list" -> ShopService.list(server, gameId);
            case "shop.buy" -> ShopService.buy(server, gameId,
                HandlerUtil.optString(args, "itemId", ""),
                readExpectedPrice(args.get("expectedPrice")));
            default -> throw new WebException("E_UNSUPPORTED", "未支持的命令: " + cmd);
        };
    }

    static Integer readExpectedPrice(JsonElement value) throws WebException {
        if (value == null || value.isJsonNull()) return null;
        if (value.isJsonPrimitive()) {
            try {
                int price = value.getAsBigDecimal().intValueExact();
                if (price >= 0) return price;
            } catch (ArithmeticException | NumberFormatException ignored) {
                // Report an invalid quote rather than treating it as absent.
            }
        }
        throw new WebException("E_VALIDATION", "expectedPrice 必须是非负整数");
    }
}
