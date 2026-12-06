package com.cowboymod.network;

import com.cowboymod.CowboyLog;
import com.cowboymod.CowboyMod;
import com.google.gson.JsonObject;
import com.habitrain.lottery.api.skin.HabiSkinApi;
import com.habitrain.lottery.api.skin.SkinDefinition;
import com.kghua.npcai.service.LangDict;
import com.kghua.npcai.webbridge.WebBridge;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/**
 * C2S：客户端离屏渲染好的皮肤图标 PNG（每张一条）。
 * 服务端落盘 lottery_skin_data/skins/ 并经 webbridge 上传网站展示。
 *
 * 3.0.0（09-29）随上游换代改版：内容包（pifu / habitrain_skins）注册的皮肤是**3D 模型**，
 * 贴图 PNG 是 UV 图集——直接当图标上传会显示成一块乱码色块。所以客户端改为离屏渲染出
 * 真实物品图标（见 client/SkinIconExporter），并在这里多带 4 个元数据字段，让网站不必猜
 * 文件名反解就能把图标挂到目录条目上（品质配色 / 类型分组都要用）。
 *
 * file 仍是 {@code <wireType>_<id>.png}：wireType 是网站既有约定的目录名（revolver → gun，
 * 沿用已上架的 300+ 张贴图命名），网站按同名 URL 取图。
 */
public record SkinIconUploadPacket(String file, byte[] png, String skinType, String skinId, String wireType,
                                   int color, String quality) implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<SkinIconUploadPacket> ID = new CustomPacketPayload.Type<>(
        ResourceLocation.fromNamespaceAndPath(CowboyMod.MOD_ID, "skin_icon_upload"));

    private static final int MAX_PNG = 512 * 1024;
    private static final int MAX_IMAGE_EDGE = 256;
    private static final int MAX_UPLOADS_PER_SECOND = 64;
    private static final Map<UUID, UploadWindow> UPLOAD_WINDOWS = new HashMap<>();
    private static final ExecutorService UPLOAD_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "skin-icon-upload");
        t.setDaemon(true);
        return t;
    });

    private record UploadWindow(long startNanos, int count) {}

    private static final Pattern SAFE_ID = Pattern.compile("[a-z0-9_.-]{1,48}");
    private static final Set<String> SKIN_TYPES = Set.of("bat", "grenade", "knife", "revolver", "hat");

    public static final StreamCodec<RegistryFriendlyByteBuf, SkinIconUploadPacket> CODEC = StreamCodec.of(
        (buf, p) -> {
            buf.writeUtf(p.file);
            buf.writeByteArray(p.png);
            buf.writeUtf(p.skinType);
            buf.writeUtf(p.skinId);
            buf.writeUtf(p.wireType);
            buf.writeInt(p.color);
            buf.writeUtf(p.quality);
        },
        buf -> new SkinIconUploadPacket(buf.readUtf(64), buf.readByteArray(MAX_PNG), buf.readUtf(16), buf.readUtf(48),
            buf.readUtf(16), buf.readInt(), buf.readUtf(16))
    );

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return ID;
    }

    public static void register() {
        PayloadTypeRegistry.playC2S().register(ID, CODEC);
        ServerPlayNetworking.registerGlobalReceiver(ID, (payload, context) -> {
            ServerPlayer player = context.player();
            context.server().execute(() -> handle(player, payload));
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
            UPLOAD_WINDOWS.remove(handler.player.getUUID()));
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> UPLOAD_WINDOWS.clear());
    }

    private static void handle(ServerPlayer player, SkinIconUploadPacket p) {
        if (!player.hasPermissions(2) || !allowUpload(player.getUUID())) return;

        String skinType = LangDict.canonical(p.skinType);
        if (!SKIN_TYPES.contains(skinType) || !SAFE_ID.matcher(p.skinId).matches()) return;
        SkinDefinition skin = HabiSkinApi.find(skinType, p.skinId).orElse(null);
        if (skin == null) return;
        String wireType = LangDict.wire(skinType);
        String file = wireType + "_" + skin.id() + ".png";
        if (!file.equals(p.file) || !wireType.equals(p.wireType)) return;
        if (p.png.length == 0 || p.png.length > MAX_PNG) return;

        final Path dir = player.server.getServerDirectory().resolve("lottery_skin_data").resolve("skins");
        final byte[] rawPng = p.png;
        final String skinId = skin.id();
        final int color = skin.color();
        final String quality = skin.quality() == null ? "" : skin.quality().id();
        UPLOAD_EXECUTOR.execute(() -> processUpload(dir, file, rawPng, skinType, skinId, wireType, color, quality));
    }

    private static void processUpload(Path dir, String file, byte[] rawPng, String skinType,
                                      String skinId, String wireType, int color, String quality) {
        byte[] png;
        try {
            png = validatedPng(rawPng);
        } catch (IOException | IllegalArgumentException e) {
            return;
        }
        if (png == null) return;

        try {
            Files.createDirectories(dir);
            Path temporary = Files.createTempFile(dir, "skin-icon-", ".tmp");
            try {
                Files.write(temporary, png);
                try {
                    Files.move(temporary, dir.resolve(file), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException ignored) {
                    Files.move(temporary, dir.resolve(file), StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temporary);
            }

            // 上传网站（base64，事件通道与 chat.game 同构）
            JsonObject ev = new JsonObject();
            ev.addProperty("type", "event");
            JsonObject body = new JsonObject();
            body.addProperty("type", "skin.icon");
            JsonObject data = new JsonObject();
            data.addProperty("file", file);
            data.addProperty("png", Base64.getEncoder().encodeToString(png));
            data.addProperty("skinType", skinType);
            data.addProperty("skinId", skinId);
            data.addProperty("wireType", wireType);
            data.addProperty("color", color);
            data.addProperty("quality", quality);
            body.add("data", data);
            ev.add("event", body);
            WebBridge.send(ev);
        } catch (Exception e) {
            CowboyLog.LOGGER.warn("[skin-icon] save/upload failed for {}: {}", file, e.toString());
        }
    }

    private static boolean allowUpload(UUID playerId) {
        long now = System.nanoTime();
        UploadWindow window = UPLOAD_WINDOWS.get(playerId);
        if (window == null || now - window.startNanos >= 1_000_000_000L) {
            UPLOAD_WINDOWS.put(playerId, new UploadWindow(now, 1));
            return true;
        }
        if (window.count >= MAX_UPLOADS_PER_SECOND) return false;
        UPLOAD_WINDOWS.put(playerId, new UploadWindow(window.startNanos, window.count + 1));
        return true;
    }

    static byte[] validatedPng(byte[] bytes) throws IOException {
        if (bytes.length == 0 || bytes.length > MAX_PNG) return null;
        var reader = ImageIO.getImageReadersByFormatName("PNG").next();
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            reader.setInput(input, true, true);
            int width = reader.getWidth(0);
            int height = reader.getHeight(0);
            if (width < 1 || height < 1 || width > MAX_IMAGE_EDGE || height > MAX_IMAGE_EDGE) return null;
            var image = reader.read(0);
            var output = new ByteArrayOutputStream();
            return ImageIO.write(image, "PNG", output) && output.size() <= MAX_PNG ? output.toByteArray() : null;
        } finally {
            reader.dispose();
        }
    }
}
