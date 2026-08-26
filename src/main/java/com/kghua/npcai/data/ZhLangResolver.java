package com.kghua.npcai.data;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kghua.npcai.NpcAiMod;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * 服务端中文翻译解析器：1.21.1 专用服务器不加载 mod 语言文件（zh_cn.json 是客户端资源），
 * Language.getInstance() 只有 vanilla en_us，图鉴 .getString() 返回英文/翻译键。
 * 这里直接从 classpath 读 SRE 依赖 jar 的 zh_cn.json（服务端资源随 jar 一起打包），
 * 供 CatalogService 等把翻译键解析成中文。查不到回退原值，不改变现有逻辑。
 */
public final class ZhLangResolver {

    private static final Map<String, String> TRANSLATIONS = new HashMap<>();

    static {
        // SRE 依赖 jar 内的中文语言文件（已确认存在于 classpath 资源）
        load("/assets/noellesroles/lang/zh_cn.json");
        load("/assets/item_intro/lang/zh_cn.json");
        load("/assets/harpymodloader/lang/zh_cn.json");
        // 本 mod 自己的中文语言文件（图鉴服务端直读演员等角色条目）
        load("/assets/western_cowboy/lang/zh_cn.json");
        NpcAiMod.LOGGER.info("[zh-lang] 服务端中文词典加载完成，共 {} 条", TRANSLATIONS.size());
    }

    private ZhLangResolver() {}

    private static void load(String path) {
        try (InputStream in = ZhLangResolver.class.getResourceAsStream(path)) {
            if (in == null) {
                NpcAiMod.LOGGER.warn("[zh-lang] 资源不存在：{}", path);
                return;
            }
            JsonObject obj = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
            for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
                if (e.getValue().isJsonPrimitive()) {
                    TRANSLATIONS.put(e.getKey(), e.getValue().getAsString());
                }
            }
        } catch (Exception e) {
            NpcAiMod.LOGGER.warn("[zh-lang] 加载 {} 失败", path, e);
        }
    }

    /** 精确查表；无此键返回 null */
    public static String lookup(String key) {
        return TRANSLATIONS.get(key);
    }

    /** 词典中存在该键（替代 Language.getInstance().has，服务端 has 只认 en_us） */
    public static boolean has(String key) {
        return TRANSLATIONS.containsKey(key);
    }

    /** 占位符代入（zh_cn 值多为 %s / %1$s 风格）；代入失败回退模板原文 */
    public static String format(String key, Object[] args) {
        String template = TRANSLATIONS.get(key);
        if (template == null) return null;
        if (args.length == 0) return template;
        try {
            Object[] strs = new Object[args.length];
            for (int i = 0; i < args.length; i++) {
                Object a = args[i];
                strs[i] = (a instanceof Component c) ? zh(c) : String.valueOf(a);
            }
            return String.format(template, strs);
        } catch (Exception e) {
            return template;
        }
    }

    /** 组件中文解析：TranslatableContents 查词典（带占位符代入），其余回退 getString() */
    public static String zh(Component c) {
        if (c.getContents() instanceof TranslatableContents tc) {
            String v = format(tc.getKey(), tc.getArgs());
            if (v != null) return v;
        }
        return c.getString();
    }
}
