package com.kghua.npcai.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.network.chat.Component;

/**
 * 列车小网站链接（客户端）：统一「是否前往列车小网站」确认屏的打开方式。
 * - 服务端路径：右键网站方块 → OpenWebsiteConfirmPacket → 这里弹确认屏；
 * - 客户端补命中路径：看模型伸出格子的部分（准星没选中方块）→ WebsiteBlockClickHandler 也调这里。
 * 确认后才调起系统默认浏览器。
 */
public final class WebsiteLink {

    public static final String URL = "https://www.kgpaly.cloud/train";

    private WebsiteLink() {}

    public static void openConfirmScreen(Minecraft client) {
        ConfirmLinkScreen confirm = new ConfirmLinkScreen(
            confirmed -> {
                if (confirmed) {
                    net.minecraft.Util.getPlatform().openUri(URL);
                }
                client.setScreen(null);
            },
            Component.literal("前往列车小网站"),
            Component.literal("是否打开外部浏览器访问列车小网站？"
                + "\n（确认后将打开您电脑上的默认浏览器）"),
            URL,
            Component.literal("前往"),
            false);
        client.setScreen(confirm);
    }
}
