package com.cowboymod.client;

import com.cowboymod.CowboyMod;
import com.cowboymod.network.SkinIconUploadPacket;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.habitrain.lottery.api.skin.HabiSkinApi;
import com.habitrain.lottery.api.skin.SkinDefinition;
import com.habitrain.lottery.api.skin.SkinItems;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import javax.imageio.ImageIO;

/**
 * 皮肤图标导出（客户端）：把内容包注册的每一个皮肤变成一张 PNG 上传网站。
 *
 * 3.0.0（09-29）为什么整体重写：
 * 旧版读本地 {@code lottery_skin_data/lottery_pool.json} 挑皮肤、再按硬编码目录去
 * {@code starrailexpress:textures/item/<dir>/<skin>.png} 取图——上游换代后这条路整块消失了：
 * 奖池 JSON 不再存在，皮肤目录改由内容包运行时注册（{@link HabiSkinApi#registrations()}），
 * 而且新内容包（pifu / habitrain_skins）的皮肤**都是 3D 模型**，贴图 PNG 是 UV 图集
 * （实测 acornhat.png / efikt_bayonetantique.png 都是一堆散乱的 UV 块），直接上传会显示成乱码。
 *
 * 所以现在：**离屏渲染真实物品图标**——和上游自己的衣柜（{@code SkinWardrobeScreen.drawIcon}
 * → {@code GuiGraphics.renderItem}）用同一条链路：{@link SkinItems#styled} 造一个带皮肤组件的
 * ItemStack，交给 {@code ItemRenderer} 按 GUI 变换画进 64×64 的 FBO，读回像素写成 PNG。
 * 这样平面贴图皮肤和 3D 模型皮肤都能得到和游戏内一致的图标。
 *
 * 渲染必须在**渲染阶段**做（HUD 回调里 GL 状态与帧都是就绪的），所以排队在 tick 里、出图在
 * HUD 回调里。全程 try/catch 硬降级：渲染链路一旦失败就永久标记 broken，退回「读平面贴图」
 * 兜底（模型链上没有 elements 的才是平面贴图，图集一律跳过——宁可网站显示剪影，也不上传乱码）。
 */
public final class SkinIconExporter {

    /** 等 10 秒再开始：让资源包/皮肤注册表就绪 */
    private static final int WAIT_TICKS = 200;
    private static final int PER_TICK = 1;
    /** 图标边长（px） */
    private static final int ICON_PX = 64;
    /** 模型占画面多少像素（物品在渲染器里是 -0.5~0.5 的归一化立方体） */
    private static final float ICON_SCALE = 48.0F;

    /** revolver 在网站上沿用既有的 gun 前缀（已上架的 300+ 张贴图都是这个命名） */
    private static final String WIRE_REVOLVER = "gun";
    private static final Set<String> TYPE_WHITELIST =
        Set.of("bat", "grenade", "knife", "revolver", "gun", "hat");

    /** 队列条目：一个待导出的皮肤 */
    private record Entry(String type, String id, String wireType, String file, int color, String quality) {}

    /** 解析出来的贴图（路径 + 原始字节） */
    private record Tex(ResourceLocation rl, byte[] png) {}

    private static final Deque<Entry> QUEUE = new ArrayDeque<>();
    // Worker threads only read the identity. Only client callbacks advance the batch.
    private static volatile ExportBatch batch;

    static final class ExportBatch {
        private int remaining;

        ExportBatch(int total) {
            remaining = total;
        }

        boolean finishOne() {
            // The queue normally still has entries when the first PNGs finish encoding.
            return remaining > 0 && --remaining == 0;
        }
    }
    private static String srvKey = "";
    private static String catHash = "";
    private static boolean queued = false;
    private static boolean done = false;
    private static boolean renderBroken = false;
    private static int total = 0;
    private static int ok = 0;
    private static int skipped = 0;
    private static int imagesRemainingThisTick;
    private static TextureTarget target;
    private static final ByteBuffer PIXEL_BUF = ByteBuffer.allocateDirect(ICON_PX * ICON_PX * 4);

    private SkinIconExporter() {}

    public static void init() {
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            imagesRemainingThisTick = 0;
            if (done || mc.player == null || !mc.player.hasPermissions(2) || mc.level == null) return;
            if (!ClientPlayNetworking.canSend(SkinIconUploadPacket.ID)) return;
            if (mc.level.getGameTime() < WAIT_TICKS) return;
            if (!queued) {
                queued = true;
                queueAll(mc);
            }
            imagesRemainingThisTick = PER_TICK;
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            batch = null;
            srvKey = ""; catHash = ""; QUEUE.clear();
            queued = false;
            done = false;
            imagesRemainingThisTick = 0;
            total = ok = skipped = 0;
            if (target != null) {
                RenderSystem.recordRenderCall(SkinIconExporter::releaseTarget);
            }
        });
        // 出图放在 HUD 回调：此时渲染线程有合法的帧与 GL 上下文，离屏 FBO 才能拿到确定像素
        HudRenderCallback.EVENT.register((graphics, delta) -> {
            if (done || QUEUE.isEmpty()) return;
            pump(Minecraft.getInstance());
        });
    }

    // ---------- 排队 ----------

    /** 枚举内容包注册的全部皮肤并入队（只算元数据，不碰资源） */
    private static boolean checkCache(Minecraft mc, List<Entry> list) {
        var s = mc.getCurrentServer();
        srvKey = (s != null && s.ip != null && !s.ip.isBlank()) ? s.ip.trim().toLowerCase(Locale.ROOT) : "local";
        try {
            var cp = new ArrayList<>(list);
            cp.sort(Comparator.comparing(Entry::file));
            var md = MessageDigest.getInstance("SHA-256");
            for (Entry e : cp) md.update((e.file()+"|"+e.type()+"|"+e.id()+"|"+e.color()+"|"+e.quality()+"\n").getBytes(StandardCharsets.UTF_8));
            catHash = HexFormat.of().formatHex(md.digest());
            Path f = FabricLoader.getInstance().getConfigDir().resolve("western_cowboy_skin_icons.cache");
            if (!Boolean.getBoolean("western_cowboy.forceSkinIconExport") && Files.isRegularFile(f)) {
                for (String ln : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                    if (ln.trim().equals(srvKey + "=" + catHash)) return true;
                }
            }
        } catch (Exception ignored) {}
        return false;
    }
    private static void saveCache(String k, String h) {
        if (k.isEmpty() || h.isEmpty()) return;
        try {
            Path f = FabricLoader.getInstance().getConfigDir().resolve("western_cowboy_skin_icons.cache");
            Map<String, String> m = new LinkedHashMap<>();
            if (Files.isRegularFile(f)) {
                for (String ln : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                    int eq = ln.indexOf('=');
                    if (eq > 0) m.put(ln.substring(0, eq).trim(), ln.substring(eq + 1).trim());
                }
            }
            m.put(k, h);
            StringBuilder sb = new StringBuilder();
            m.forEach((kk, vv) -> sb.append(kk).append('=').append(vv).append('\n'));
            Files.writeString(f, sb.toString(), StandardCharsets.UTF_8);
        } catch (Exception ignored) {}
    }
    private static void queueAll(Minecraft mc) {
        List<SkinDefinition> all;
        try {
            all = HabiSkinApi.registrations();
        } catch (Throwable t) {
            CowboyMod.LOGGER.warn("[skin-icon] 读取皮肤注册表失败: {}", t.toString());
            done = true;
            return;
        }
        if (all == null || all.isEmpty()) {
            CowboyMod.LOGGER.info("[skin-icon] 皮肤注册表为空，跳过导出");
            done = true;
            return;
        }

        Set<String> seen = new LinkedHashSet<>();
        for (SkinDefinition d : all) {
            if (d == null) continue;
            String type = d.type();
            String id = d.id();
            if (type == null || id == null || !TYPE_WHITELIST.contains(type)) {
                skipped++; // 上游以后新增类型：跳过而不是崩（网站有剪影兜底）
                continue;
            }
            String wire = wireType(type);
            String file = wire + "_" + id + ".png";
            if (!seen.add(file)) continue; // 同 id 重复注册（内容包重载）只导一次
            String quality = d.quality() == null ? "" : d.quality().id();
            QUEUE.add(new Entry(type, id, wire, file, d.color(), quality));
        }

        total = QUEUE.size();
        if (total == 0) { done = true; return; }
        if (checkCache(mc, new ArrayList<>(QUEUE))) {
            QUEUE.clear(); done = true;
            CowboyMod.LOGGER.info("[skin-icon] 皮肤目录指纹未变（{} 条），跳过重复导出", total);
            return;
        }
        batch = new ExportBatch(total);
        CowboyMod.LOGGER.info("[skin-icon] 排队 {} 张图标（共 {} 条注册）", total, all.size());
    }

    private static String wireType(String type) {
        return "revolver".equals(type) ? WIRE_REVOLVER : type;
    }

    // ---------- 出图 ----------

    private static void pump(Minecraft mc) {
        ExportBatch current = batch;
        if (current == null) return;
        String k = srvKey, h = catHash;
        String exportDirProp = System.getProperty("western_cowboy.exportIconsDir", "").trim();
        Path exportDir = exportDirProp.isEmpty() ? null : Path.of(exportDirProp);
        while (imagesRemainingThisTick > 0 && !QUEUE.isEmpty()) {
            imagesRemainingThisTick--;
            Entry e = QUEUE.poll();
            if (e == null) break;
            byte[] prebaked = exportDir == null ? readPrebakedFlatIcon(mc, e) : null;
            byte[] raw = prebaked != null ? null : renderIcon(mc, e);
            Util.ioPool().execute(() -> {
                if (current != batch) return;
                byte[] png = prebaked;
                if (png == null && raw != null) png = encodeRgba(raw);
                if (png == null) png = flatTexture(mc, e);
                if (png != null && exportDir != null) {
                    try {
                        Path dest = exportDir.resolve(e.type()).resolve(e.id() + ".png");
                        Files.createDirectories(dest.getParent());
                        Files.write(dest, png);
                    } catch (Exception ex) {
                        CowboyMod.LOGGER.warn("[skin-icon] 写盘导出失败 {}/{}: {}", e.type(), e.id(), ex.toString());
                    }
                }
                byte[] outPng = png;
                mc.execute(() -> {
                    if (current != batch) return;
                    if (outPng != null && ClientPlayNetworking.canSend(SkinIconUploadPacket.ID)) {
                        ClientPlayNetworking.send(new SkinIconUploadPacket(
                            e.file(), outPng, e.type(), e.id(), e.wireType(), e.color(), e.quality()));
                        ok++;
                    } else {
                        skipped++;
                    }
                    if (current.finishOne()) {
                        batch = null;
                        done = true; releaseTarget();
                        if (ok > 0) saveCache(k, h);
                        CowboyMod.LOGGER.info("[skin-icon] 导出完成：成功 {}，跳过 {}（共 {}）", ok, skipped, total);
                    }
                });
            });
        }
        if (QUEUE.isEmpty() && target != null) releaseTarget();
    }

    /** 优先直接读取离线烘焙的 64×64 平面皮肤图标，避免 OP 进服时把 650+ 3D 皮肤一次性拉入显存。 */
    private static byte[] readPrebakedFlatIcon(Minecraft mc, Entry e) {
        try {
            ResourceLocation flat = com.habitrain.lottery.api.skin.client.asset.SkinAssetApi.resolveFlatIcon(
                    e.type(), e.id());
            if (flat == null) return null;
            var res = mc.getResourceManager().getResource(flat);
            if (res.isEmpty()) return null;
            try (InputStream in = res.get().open()) {
                return in.readAllBytes();
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 离屏渲染：把带皮肤组件的 ItemStack 按 GUI 变换画进 FBO，读回像素转 PNG。
     * 任何一步抛错/出空图 → 永久关闭渲染（不逐张刷屏），由调用方退回贴图兜底。
     */
    private static byte[] renderIcon(Minecraft mc, Entry e) {
        if (renderBroken) return null;

        ItemStack stack;
        try {
            stack = SkinItems.styled(e.type(), e.id());
        } catch (Throwable t) {
            CowboyMod.LOGGER.warn("[skin-icon] 构造皮肤物品失败，关闭渲染导出: {}", t.toString());
            renderBroken = true;
            return null;
        }
        if (stack == null || stack.isEmpty()) {
            return null; // 该皮肤没有可用物品（内容包未绑定装备）：逐条跳过，不是渲染链路的错
        }

        TextureTarget rt = target(mc);
        if (rt == null) {
            renderBroken = true;
            return null;
        }

        Matrix4f savedProj = new Matrix4f(RenderSystem.getProjectionMatrix());
        VertexSorting savedSorting = RenderSystem.getVertexSorting();
        var modelView = RenderSystem.getModelViewStack();
        boolean pushed = false;
        try {
            rt.setClearColor(0.0F, 0.0F, 0.0F, 0.0F);
            rt.clear(Minecraft.ON_OSX);
            rt.bindWrite(true);

            // 自建正交投影：不依赖 GUI 那套 z 轴约定（用的是对称 z 范围，z=0 必然落在中间）
            RenderSystem.setProjectionMatrix(
                new Matrix4f().setOrtho(0.0F, ICON_PX, ICON_PX, 0.0F, -2048.0F, 2048.0F),
                VertexSorting.ORTHOGRAPHIC_Z);
            // 视图矩阵固定为单位阵：物品的坐标变换全部由下面这个 PoseStack 提供
            modelView.pushMatrix();
            modelView.identity();
            RenderSystem.applyModelViewMatrix();
            pushed = true;

            RenderSystem.enableDepthTest();
            RenderSystem.depthFunc(GL11.GL_LEQUAL);

            PoseStack pose = new PoseStack();
            pose.translate(ICON_PX / 2.0F, ICON_PX / 2.0F, 0.0F);
            pose.scale(ICON_SCALE, -ICON_SCALE, ICON_SCALE); // y 翻转：与 GuiGraphics.renderItem 同款

            MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
            var model = mc.getItemRenderer().getModel(stack, mc.level, null, 0);
            mc.getItemRenderer().render(stack, ItemDisplayContext.GUI, false, pose, buffers,
                LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, model);
            buffers.endBatch();

            byte[] png = readPixels();
            if (png == null) {
                CowboyMod.LOGGER.warn("[skin-icon] 离屏渲染读回失败，关闭渲染导出，改用贴图兜底");
                renderBroken = true;
            }
            return png;
        } catch (Throwable t) {
            CowboyMod.LOGGER.warn("[skin-icon] 离屏渲染异常，关闭渲染导出，改用贴图兜底: {}", t.toString());
            renderBroken = true;
            return null;
        } finally {
            if (pushed) {
                modelView.popMatrix();
                RenderSystem.applyModelViewMatrix();
            }
            RenderSystem.setProjectionMatrix(savedProj, savedSorting);
            rt.unbindWrite();
            mc.getMainRenderTarget().bindWrite(true); // 必须还给主帧缓冲，否则这一帧的画面会错乱
        }
    }

    /** 读回 FBO 颜色缓冲 → PNG（GL 原点在左下，逐行翻转） */
    private static byte[] readPixels() {
        try {
            PIXEL_BUF.clear();
            RenderSystem.readPixels(0, 0, ICON_PX, ICON_PX, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, PIXEL_BUF);
            PIXEL_BUF.rewind();
            byte[] raw = new byte[ICON_PX * ICON_PX * 4];
            PIXEL_BUF.get(raw);
            for (int i = 3; i < raw.length; i += 4) if (raw[i] != 0) return raw;
            return null;
        } catch (Throwable t) { return null; }
    }
    private static byte[] encodeRgba(byte[] raw) {
        try {
            BufferedImage img = new BufferedImage(ICON_PX, ICON_PX, BufferedImage.TYPE_INT_ARGB);
            int[] row = new int[ICON_PX]; int idx = 0;
            for (int y = 0; y < ICON_PX; y++) {
                for (int x = 0; x < ICON_PX; x++) {
                    int r = raw[idx++] & 0xFF, g = raw[idx++] & 0xFF, b = raw[idx++] & 0xFF, a = raw[idx++] & 0xFF;
                    row[x] = (a << 24) | (r << 16) | (g << 8) | b;
                }
                img.setRGB(0, ICON_PX - 1 - y, ICON_PX, 1, row, 0, ICON_PX);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream(2048);
            ImageIO.write(img, "png", out);
            return out.toByteArray();
        } catch (Throwable t) { return null; }
    }

    private static TextureTarget target(Minecraft mc) {
        try {
            if (target == null) {
                target = new TextureTarget(ICON_PX, ICON_PX, true, false);
            }
            return target;
        } catch (Throwable t) {
            CowboyMod.LOGGER.warn("[skin-icon] 创建离屏缓冲失败: {}", t.toString());
            return null;
        }
    }

    private static void releaseTarget() {
        if (target != null) {
            try {
                target.destroyBuffers();
            } catch (Throwable ignored) {
            }
            target = null;
        }
    }

    // ---------- 兜底：平面贴图 ----------

    /**
     * 读模型的贴图 PNG 直接当图标。仅当整条模型链都是「平面物品」（没有 elements）时可用——
     * 3D 模型的贴图是 UV 图集，当图标就是乱码，宁可返回 null 让网站显示剪影。
     */
    private static byte[] flatTexture(Minecraft mc, Entry e) {
        try {
            Optional<SkinDefinition> found = HabiSkinApi.find(e.type(), e.id());
            if (found.isEmpty()) return null;
            SkinDefinition d = found.get();

            List<ResourceLocation> models = new ArrayList<>();
            // 用了默认模型的皮肤：默认模型只是「上游自己的一张通用图」，真图在 legacy（SRE 内容包）里
            if (d.usesDefaultModel()) {
                addIfNotNull(models, d.legacyModel(false));
            }
            addIfNotNull(models, d.model(false));
            addIfNotNull(models, d.legacyModel(false));

            for (ResourceLocation model : models) {
                Tex tex = walkModel(mc, model, 0);
                if (tex != null) {
                    return cropAnimatedFrame(mc, tex.rl(), tex.png());
                }
            }
        } catch (Throwable t) {
            // 单个皮肤解析失败不影响其余，也不该刷屏（渲染链路正常时根本走不到这里）
        }
        return null;
    }

    private static void addIfNotNull(List<ResourceLocation> out, ResourceLocation rl) {
        if (rl != null && !out.contains(rl)) out.add(rl);
    }

    /** 沿 parent 链找贴图；链上任一层带 elements（3D 模型）→ 判定为图集，整体放弃 */
    private static Tex walkModel(Minecraft mc, ResourceLocation model, int depth) {
        if (depth > 8 || model == null) return null;
        JsonObject json = readJson(mc, "assets/" + model.getNamespace() + "/models/" + model.getPath() + ".json");
        if (json == null) return null;
        if (json.has("elements")) return null;

        JsonElement textures = json.get("textures");
        if (textures != null && textures.isJsonObject()) {
            for (Map.Entry<String, JsonElement> en : textures.getAsJsonObject().entrySet()) {
                JsonElement v = en.getValue();
                if (v == null || !v.isJsonPrimitive()) continue;
                String ref = v.getAsString();
                if (ref == null || ref.isBlank() || ref.startsWith("#")) continue; // #x 是模型内部引用
                for (ResourceLocation tex : resolveRef(model.getNamespace(), ref, false)) {
                    byte[] png = readPng(mc, "assets/" + tex.getNamespace() + "/textures/" + tex.getPath() + ".png");
                    if (png != null) return new Tex(tex, png);
                }
            }
        }

        JsonElement parent = json.get("parent");
        if (parent != null && parent.isJsonPrimitive()) {
            String ref = parent.getAsString();
            for (ResourceLocation p : resolveRef(model.getNamespace(), ref, true)) {
                Tex tex = walkModel(mc, p, depth + 1);
                if (tex != null) return tex;
            }
        }
        return null;
    }

    /**
     * 解析模型 JSON 里的引用。带命名空间的原样用；不带的话：
     * parent 默认 minecraft（vanilla 约定），textures 先试本模型的命名空间再试 minecraft。
     * 都不中时再试「补上模型自己所在目录」的写法（个别内容包这么写）。
     */
    private static List<ResourceLocation> resolveRef(String ns, String ref, boolean isParent) {
        List<ResourceLocation> out = new ArrayList<>(3);
        if (ref == null || ref.isBlank()) return out;
        if (ref.indexOf(':') >= 0) {
            ResourceLocation rl = ResourceLocation.tryParse(ref);
            if (rl != null) out.add(rl);
            return out;
        }
        String[] order = isParent ? new String[] {"minecraft", ns} : new String[] {ns, "minecraft"};
        for (String n : order) {
            ResourceLocation rl = ResourceLocation.tryParse(n + ":" + ref);
            if (rl != null && !out.contains(rl)) out.add(rl);
        }
        return out;
    }

    private static JsonObject readJson(Minecraft mc, String path) {
        try {
            var res = mc.getResourceManager().getResource(ResourceLocation.parse(path));
            if (res.isEmpty()) return null;
            try (InputStream in = res.get().open()) {
                String body = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                JsonElement el = JsonParser.parseString(body);
                return el != null && el.isJsonObject() ? el.getAsJsonObject() : null;
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private static byte[] readPng(Minecraft mc, String path) {
        try {
            var res = mc.getResourceManager().getResource(ResourceLocation.parse(path));
            if (res.isEmpty()) return null;
            try (InputStream in = res.get().open()) {
                return in.readAllBytes();
            }
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 动画贴图裁剪：资源包内动画贴图（带同名 .mcmeta）是 W x N*W 的多帧竖排图，整张上传会显示成
     * "同一皮肤复制 N 份"；有 .mcmeta 且 高为宽的整数倍 → 裁剪取第一帧（顶部 WxW）。
     * 非动画贴图（含普通长条物品图）原样返回，绝不误伤。裁剪失败回退原图。
     */
    private static byte[] cropAnimatedFrame(Minecraft mc, ResourceLocation tex, byte[] png) {
        try {
            String base = "assets/" + tex.getNamespace() + "/textures/" + tex.getPath() + ".png";
            var meta = mc.getResourceManager().getResource(ResourceLocation.parse(base + ".mcmeta"));
            if (meta.isEmpty()) return png;
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(png));
            if (img == null) return png;
            int w = img.getWidth();
            int h = img.getHeight();
            if (w <= 0 || h <= 0 || h % w != 0) return png;
            BufferedImage frame = new BufferedImage(w, w, BufferedImage.TYPE_INT_ARGB);
            frame.getGraphics().drawImage(img.getSubimage(0, 0, w, w), 0, 0, null);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(frame, "png", out);
            return out.toByteArray();
        } catch (Exception e) {
            return png;
        }
    }
}
