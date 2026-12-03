package com.cowboymod.network;

import com.cowboymod.CowboyMod;
import com.google.gson.JsonObject;
import com.kghua.npcai.webbridge.WebBridge;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Set;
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

    /** 图标体积上限：64x64 PNG 正常 1~3KB，超过说明有人在塞东西 */
    private static final int MAX_PNG = 512 * 1024;
    /** 皮肤 id 白名单（与上游 SkinDefinition 的 [a-z0-9_.-]{1,48} 同构） */
    private static final Pattern SAFE_ID = Pattern.compile("[a-z0-9_.-]{1,48}");
    /** 网站图标文件名前缀（revolver 用既有的 gun） */
    private static final Set<String> WIRE_TYPES = Set.of("bat", "grenade", "knife", "gun", "hat");
    /** 上游注册表的规范类型（gun 只是输入别名） */
    private static final Set<String> SKIN_TYPES = Set.of("bat", "grenade", "knife", "revolver", "hat");
    private static final Set<String> QUALITIES = Set.of("white", "blue", "purple", "gold", "red");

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
        buf -> new SkinIconUploadPacket(buf.readUtf(), buf.readByteArray(), buf.readUtf(), buf.readUtf(),
            buf.readUtf(), buf.readInt(), buf.readUtf())
    );

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return ID;
    }

    public static void register() {
        PayloadTypeRegistry.playC2S().register(ID, CODEC);
        ServerPlayNetworking.registerGlobalReceiver(ID, (payload, context) -> {
            MinecraftServer server = context.player().server;
            server.execute(() -> handle(server, payload));
        });
    }

    private static void handle(MinecraftServer server, SkinIconUploadPacket p) {
        if (!valid(p)) {
            CowboyMod.LOGGER.warn("[skin-icon] 丢弃可疑图标包: file={} type={} id={}", p.file, p.skinType, p.skinId);
            return;
        }

        try {
            Path dir = server.getServerDirectory().resolve("lottery_skin_data").resolve("skins");
            Files.createDirectories(dir);
            Path target = dir.resolve(p.file).normalize();
            if (!target.startsWith(dir)) return;
            Files.write(target, p.png);

            // 上传网站（base64，事件通道与 chat.game 同构）
            JsonObject ev = new JsonObject();
            ev.addProperty("type", "event");
            JsonObject body = new JsonObject();
            body.addProperty("type", "skin.icon");
            JsonObject data = new JsonObject();
            data.addProperty("file", p.file);
            data.addProperty("png", Base64.getEncoder().encodeToString(p.png));
            data.addProperty("skinType", p.skinType);
            data.addProperty("skinId", p.skinId);
            data.addProperty("wireType", p.wireType);
            data.addProperty("color", p.color);
            data.addProperty("quality", p.quality);
            body.add("data", data);
            ev.add("event", body);
            WebBridge.send(ev);
        } catch (Exception e) {
            CowboyMod.LOGGER.warn("[skin-icon] save/upload failed for {}: {}", p.file, e.toString());
        }
    }

    /**
     * 白名单校验：文件名必须是 {@code wireType_skinId.png}，各字段必须落在已知集合内。
     * 这是对客户端（可能被改包）的唯一防线——文件名直接决定服务端写盘路径，不能只靠正则。
     */
    private static boolean valid(SkinIconUploadPacket p) {
        if (p == null || p.file == null || p.png == null || p.png.length == 0 || p.png.length > MAX_PNG) return false;
        if (p.skinType == null || p.skinId == null || p.wireType == null || p.quality == null) return false;
        if (!SKIN_TYPES.contains(p.skinType) || !WIRE_TYPES.contains(p.wireType)) return false;
        if (!p.quality.isEmpty() && !QUALITIES.contains(p.quality)) return false;
        if (!SAFE_ID.matcher(p.skinId).matches()) return false;
        return p.file.equals(p.wireType + "_" + p.skinId + ".png");
    }
}
