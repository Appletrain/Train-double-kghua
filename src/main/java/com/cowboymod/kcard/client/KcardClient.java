package com.cowboymod.kcard.client;

import com.cowboymod.CowboyMod;
import com.cowboymod.kcard.KcardWearComponent;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.fabricmc.fabric.api.client.rendering.v1.CoreShaderRegistrationCallback;
import net.fabricmc.fabric.api.client.rendering.v1.LivingEntityFeatureRendererRegistrationCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * K卡客户端入口：闪卡核心着色器注册 + 客户端开关 + 视觉常量（与网站逐值对齐，改前先核对 kcards.js / app.bundle.js）。
 *
 * <p>降级：着色器未就绪或开关关闭 → {@link KcardItemRenderHook} 自动走静态贴图路径；
 * 渲染异常连续超过阈值 → 整局退回兜底模型（不刷屏日志）。
 */
public final class KcardClient {
    private KcardClient() {}

    public static final ResourceLocation SHADER_ID =
        ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "kcard_holo");

    /** GUI 槽位缩放：卡片 2:3（1×1.5），0.6 → 9.6×14.4px，放进 16×16 槽不越界。 */
    public static final float GUI_SCALE = 0.6f;

    private static final long EPOCH_NS = System.nanoTime();
    private static final AtomicBoolean WARNED_TRANSIENT = new AtomicBoolean();
    private static final AtomicBoolean WARNED_BROKEN = new AtomicBoolean();
    private static volatile ShaderInstance shader;
    private static boolean dynamic = true;
    private static boolean swing = true;
    private static boolean starDrift = true;
    private static int failCount;
    private static boolean broken;

    // —— 佩戴渲染（M5.5）：demo display 之上叠加的缩放倍率 + 三槽微调（1/16 格；锚点本体=KcardWearLayer 常量） ——
    // 旧键（wearScale / wearOffsetWrist / wearOffsetChest / wearOffsetArm）M5.5 起不再读取：
    // 旧值是手调锚点的配套参数，若沿用同名会被旧配置文件里的非 0 值叠加毁掉新锚点链 → 全部换新键名。
    private static float wearScaleMul = 1f;
    private static final float[] WEAR_NUDGE_WRIST = {0f, 0f, 0f};
    private static final float[] WEAR_NUDGE_CHEST = {0f, 0f, 0f};
    private static final float[] WEAR_NUDGE_SHOULDER = {0f, 0f, 0f}; // 修复批三（实机四批方向澄清）：撤销上批向肩头上的 y−1（用户：「你先下移回来」）；「把卡的位置往手臂，也就是身体那边移动」的贴平量=瘦臂专属物理补偿 KcardWearLayer.SHOULDER_SLIM_PUSH（+0.5px；宽臂 demo 锚点已贴平无余量，满 1px 会把卡整片沉进手臂致不可见）。配置仍可在此之上叠加微调。
    private static final float[] NUDGE_WRIST_CFG = WEAR_NUDGE_WRIST.clone();
    private static final float[] NUDGE_CHEST_CFG = WEAR_NUDGE_CHEST.clone();
    private static final float[] NUDGE_SHOULDER_CFG = WEAR_NUDGE_SHOULDER.clone();

    public static void init() {
        net.fabricmc.fabric.api.resource.ResourceManagerHelper.get(net.minecraft.server.packs.PackType.CLIENT_RESOURCES)
                .registerReloadListener(new net.fabricmc.fabric.api.resource.SimpleSynchronousResourceReloadListener() {
                    @Override public ResourceLocation getFabricId() { return SHADER_ID.withPath("kcard_textures"); }
                    @Override public void onResourceManagerReload(net.minecraft.server.packs.resources.ResourceManager manager) {
                        KcardTextures.reset();
                    }
                });
        loadConfig();
        CoreShaderRegistrationCallback.EVENT.register(ctx ->
            ctx.register(SHADER_ID, DefaultVertexFormat.NEW_ENTITY, s -> shader = s));
        // 佩戴层注册（fabric-rendering-v1：玩家渲染器构造时回调，瘦/宽两个 PlayerRenderer 实例各触发一次，
        // 各绑各自模型 → 几何天然正确；见 KcardWearLayer）
        LivingEntityFeatureRendererRegistrationCallback.EVENT.register((entityType, entityRenderer, registrationHelper, context) -> {
            if (entityType == EntityType.PLAYER && entityRenderer instanceof PlayerRenderer pr) {
                registrationHelper.register(new KcardWearLayer(pr));
            }
        });
        KcardClientNet.init(); // S2C 收包 → 展示界面
        CowboyMod.LOGGER.info("[kcard] 客户端渲染初始化（dynamic_shader={}，swing={}，starDrift={}）", dynamic, swing, starDrift);
    }

    /** 佩戴卡缩放倍率（config `wearScaleMul`，默认 1.0）：乘在 demo display scale 之上、绕卡片中心。 */
    public static float wearScaleMul() {
        return wearScaleMul;
    }

    /** 佩戴锚点微调（config `wearNudgeWrist/Chest/Shoulder`，1/16 格）：返回拷贝，调用方可直接用。 */
    public static float[] wearNudge(int slot) {
        return switch (slot) {
            case KcardWearComponent.SLOT_CHEST -> NUDGE_CHEST_CFG.clone();
            case KcardWearComponent.SLOT_SHOULDER -> NUDGE_SHOULDER_CFG.clone();
            default -> NUDGE_WRIST_CFG.clone();
        };
    }

    public static ShaderInstance shader() {
        return broken ? null : shader;
    }

    public static boolean dynamicEnabled() {
        return dynamic && !broken;
    }

    /** 死正自动缓摆开关（config `swingAnimation`，默认开）：GUI/第一人称是否叠加自动摇摆。 */
    public static boolean swingEnabled() {
        return swing;
    }

    /** 星点漂移开关（config `starDrift`，默认开）：星野缓慢流动 + 局部起伏；关闭则星点静止。 */
    public static boolean starDriftEnabled() {
        return starDrift;
    }

    /** 渲染层异常上报：少量异常容忍（资源重载瞬时态），持续异常整局停用动态路径。 */
    public static void reportRenderFailure(Throwable t) {
        if (++failCount > 20) {
            broken = true;
            if (WARNED_BROKEN.compareAndSet(false, true)) {
                CowboyMod.LOGGER.warn("[kcard] 闪卡渲染反复异常，本局已停用动态路径（重启恢复）: {}", t.toString());
            }
        } else if (WARNED_TRANSIENT.compareAndSet(false, true)) {
            // 仅提示第一条瞬时异常；停用提示用独立标志，不会因瞬时提示抢占而永远打不出。
            CowboyMod.LOGGER.warn("[kcard] 闪卡渲染异常（瞬时容忍）: {}", t.toString());
        }
    }

    /** 客户端启动以来的秒数（驱动卡片飞点闪烁）。 */
    public static float timeSeconds() {
        return (System.nanoTime() - EPOCH_NS) / 1.0e9f;
    }

    /** 网站 card-config 的 foil 强度：silver 0.3 / gold 0.6 / pearl 0.9 / exclusive 0.8（三代「专属炫彩」）。 */
    public static float foil(String finish) {
        return switch (finish) {
            case "silver" -> 0.3f;
            case "gold" -> 0.6f;
            case "pearl" -> 0.9f;
            case "exclusive" -> 0.8f;
            default -> 0.5f;
        };
    }

    /** 网站 uniform 映射 {pearl:0, silver:1, original:2, gold:3, exclusive:4}（original 本批没有）。 */
    public static float finishId(String finish) {
        return switch (finish) {
            case "pearl" -> 0f;
            case "silver" -> 1f;
            case "gold" -> 3f;
            case "exclusive" -> 4f;
            default -> 1f;
        };
    }

    /** 网站背板样式 {white:0, black:1, gold:2, rainbow:3}。 */
    public static float backStyle(String back) {
        return switch (back) {
            case "white" -> 0f;
            case "black" -> 1f;
            case "gold" -> 2f;
            case "rainbow" -> 3f;
            default -> 0f;
        };
    }

    private static void loadConfig() {
        Path path = FabricLoader.getInstance().getConfigDir().resolve("western_cowboy-kcard-client.json");
        try {
            if (Files.exists(path)) {
                JsonObject o = JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8)).getAsJsonObject();
                if (o.has("dynamicShader")) dynamic = o.get("dynamicShader").getAsBoolean();
                if (o.has("swingAnimation")) swing = o.get("swingAnimation").getAsBoolean();
                if (o.has("starDrift")) starDrift = o.get("starDrift").getAsBoolean();
                // 佩戴（M5.5）：旧配置文件无这些键 → 用默认值；删键也可回到默认
                if (o.has("wearScaleMul")) wearScaleMul = o.get("wearScaleMul").getAsFloat();
                readVec3(o, "wearNudgeWrist", NUDGE_WRIST_CFG);
                readVec3(o, "wearNudgeChest", NUDGE_CHEST_CFG);
                readVec3(o, "wearNudgeShoulder", NUDGE_SHOULDER_CFG);
                // 旧键（M5 手调锚点时代的配套参数）不再读取：仅提示一次，不写回文件、不删
                if (o.has("wearScale") || o.has("wearOffsetWrist") || o.has("wearOffsetChest") || o.has("wearOffsetArm")) {
                    CowboyMod.LOGGER.info("[kcard] 检测到旧版佩戴配置键（wearScale / wearOffset*）：M5.5 起锚点按演示模型重算，"
                        + "这些键已忽略（无害）；如需微调请改用 wearScaleMul / wearNudgeWrist / wearNudgeChest / wearNudgeShoulder");
                }
            } else {
                JsonObject o = new JsonObject();
                o.addProperty("dynamicShader", true);
                o.addProperty("swingAnimation", true);
                o.addProperty("starDrift", true);
                o.addProperty("wearScaleMul", wearScaleMul);
                o.add("wearNudgeWrist", vec3(WEAR_NUDGE_WRIST));
                o.add("wearNudgeChest", vec3(WEAR_NUDGE_CHEST));
                o.add("wearNudgeShoulder", vec3(WEAR_NUDGE_SHOULDER));
                Files.writeString(path, o.toString(), StandardCharsets.UTF_8);
            }
        } catch (Exception ex) {
            CowboyMod.LOGGER.warn("[kcard] 客户端配置读取失败，用默认值: {}", ex.toString());
        }
    }

    /** JSON 三元素数组 → float[3]（元素数不符/解析失败保持现值）。 */
    private static void readVec3(JsonObject o, String key, float[] out) {
        if (!o.has(key)) return;
        try {
            JsonArray a = o.getAsJsonArray(key);
            if (a.size() == 3) {
                out[0] = a.get(0).getAsFloat();
                out[1] = a.get(1).getAsFloat();
                out[2] = a.get(2).getAsFloat();
            }
        } catch (Exception ignored) {
            // 保持默认，不因一个坏键拖垮整份配置
        }
    }

    private static JsonArray vec3(float[] v) {
        JsonArray a = new JsonArray();
        a.add(v[0]);
        a.add(v[1]);
        a.add(v[2]);
        return a;
    }
}
