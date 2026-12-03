package com.kghua.npcai.webbridge.handlers;

import com.google.gson.JsonObject;
import com.kghua.npcai.service.SkinCatalogService;
import com.kghua.npcai.webbridge.CommandDispatcher;
import com.kghua.npcai.webbridge.WebException;
import net.minecraft.server.MinecraftServer;

/**
 * 全服皮肤目录：{@code skins.catalog}。
 *
 * 网站的交易页 / 我的 / 首页原先硬编码「5 个类型 + 静态中文名表」，内容包一换就得跟着改代码。
 * 这个命令把权威目录推给网站——类型清单、每个类型有多少皮肤、每件的中文名与品质，
 * 全来自内容包注册（{@code HabiSkinApi.registrations()}），网站照着生成分组即可。
 *
 * ★ 不需要 gameId（目录是全局的，与调用者是谁无关），所以不走 requireGameId。
 * ★ 结果会随内容包变化，但一次进程内不会变 → {@link SkinCatalogService} 内部有缓存，
 *   频繁调用不会每次扫一遍全部注册项。
 * ★ 类型对外一律 wire（revolver → gun）：网站上已有 300+ 张 {@code gun_<id>.png} 图标
 *   与历史挂牌数据，换词汇表等于把它们全废掉；换算只在 mod 内部做。
 */
public class SkinCatalogHandler implements CommandDispatcher.Handler {

    @Override
    public JsonObject handle(MinecraftServer server, String cmd, JsonObject args) throws Exception {
        return switch (cmd) {
            case "skins.catalog" -> SkinCatalogService.catalog(server);
            default -> throw new WebException("E_UNSUPPORTED", "未支持的命令: " + cmd);
        };
    }
}
