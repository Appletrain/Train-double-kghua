package com.cowboymod;

import com.google.gson.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

/** Checks the source-to-packaged asset graph. Does not claim to validate rendering or asset licences. */
public final class ResourceGraphSelfTest {
    private static final ClassLoader LOADER = ResourceGraphSelfTest.class.getClassLoader();
    private static final Set<String> LOCAL_NAMESPACES = Set.of("western_cowboy", "huarolemods", "starrailexpress");
    public static void main(String[] args) throws Exception {
        Path root = Path.of("src/main/resources");
        int jsonCount = 0;
        try (var files = Files.walk(root)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                String relative = root.relativize(file).toString().replace('\\', '/');
                if (!relative.endsWith(".json") && !relative.endsWith(".mcmeta")) continue;
                JsonElement parsed = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
                jsonCount++;
                if (!parsed.isJsonObject()) continue;
                JsonObject object = parsed.getAsJsonObject();
                String[] parts = relative.split("/");
                if (parts.length >= 3 && parts[0].equals("assets")) {
                    String ns = parts[1];
                    if (parts[2].equals("models")) verifyModel(object, ns, relative, "");
                    if (parts[2].equals("blockstates")) verifyBlockstate(object, ns, relative);
                    if (parts[2].equals("particles") && object.has("textures")) {
                        for (JsonElement texture : object.getAsJsonArray("textures"))
                            resource(texture.getAsString(), ns, "textures/", ".png", "", relative);
                    }
                    if (parts[2].equals("sounds.json")) verifySounds(object, ns, relative);
                }
                // Resource packs are not in the default resource namespace. Check their own root.
                if (relative.startsWith("resourcepacks/") && relative.contains("/assets/")
                    && relative.contains("/models/")) {
                    int at = relative.indexOf("/assets/");
                    String prefix = relative.substring(0, at + 1);
                    String ns = relative.substring(at + 8).split("/")[0];
                    verifyModel(object, ns, relative, prefix);
                }
            }
        }
        JsonObject catalog = JsonParser.parseString(Files.readString(
            root.resolve("assets/western_cowboy/kcard_catalog.json"))).getAsJsonObject();
        for (JsonElement cardEl : catalog.getAsJsonArray("cards")) {
            JsonObject card = cardEl.getAsJsonObject();
            String slug = card.get("slug").getAsString();
            for (String finish : new String[]{"silver", "gold", "pearl"})
                exists("assets/western_cowboy/textures/kcard/front/" + slug + "-legendary-" + finish + ".png", slug);
            if (card.has("exclusive") && !card.get("exclusive").isJsonNull())
                exists("assets/western_cowboy/textures/kcard/front/" + slug + "-legendary-exclusive.png", slug);
        }
        for (String back : catalog.getAsJsonObject("backs").keySet())
            exists("assets/western_cowboy/textures/kcard/back/" + back + ".png", "card backs");
        exists("assets/western_cowboy/textures/entity/warden_arms.png", "warden");
        exists("assets/western_cowboy/shaders/core/kcard_holo.vsh", "shader");
        exists("assets/western_cowboy/shaders/core/kcard_holo.fsh", "shader");
        System.out.println("ResourceGraphSelfTest passed: parsed " + jsonCount + " JSON/MCMeta files");
    }
    private static void verifyModel(JsonObject object, String ns, String source, String prefix) {
        if (object.has("parent")) resource(object.get("parent").getAsString(), ns, "models/", ".json", prefix, source);
        if (object.has("textures")) {
            for (JsonElement value : object.getAsJsonObject("textures").asMap().values()) {
                String texture = value.getAsString();
                if (!texture.startsWith("#")) resource(texture, ns, "textures/", ".png", prefix, source);
            }
        }
        if (object.has("overrides")) for (JsonElement override : object.getAsJsonArray("overrides")) {
            JsonObject o = override.getAsJsonObject();
            if (o.has("model")) resource(o.get("model").getAsString(), ns, "models/", ".json", prefix, source);
        }
    }
    private static void verifyBlockstate(JsonElement node, String ns, String source) {
        if (node.isJsonArray()) for (JsonElement child : node.getAsJsonArray()) verifyBlockstate(child, ns, source);
        else if (node.isJsonObject()) for (var field : node.getAsJsonObject().entrySet()) {
            if (field.getKey().equals("model")) resource(field.getValue().getAsString(), ns, "models/", ".json", "", source);
            else verifyBlockstate(field.getValue(), ns, source);
        }
    }
    private static void verifySounds(JsonObject root, String ns, String source) {
        for (var event : root.entrySet()) {
            JsonArray sounds = event.getValue().getAsJsonObject().getAsJsonArray("sounds");
            if (sounds == null) continue;
            for (JsonElement sound : sounds) {
                if (sound.isJsonPrimitive()) resource(sound.getAsString(), ns, "sounds/", ".ogg", "", source);
                else {
                    JsonObject s = sound.getAsJsonObject();
                    if (!s.has("type") || !s.get("type").getAsString().equals("event"))
                        resource(s.get("name").getAsString(), ns, "sounds/", ".ogg", "", source);
                }
            }
        }
    }
    private static void resource(String id, String defaultNs, String folder, String extension, String prefix, String source) {
        String[] parts = id.split(":", 2);
        String ns = parts.length == 2 ? parts[0] : (folder.equals("sounds/") ? defaultNs : "minecraft");
        String path = parts.length == 2 ? parts[1] : parts[0];
        if (ns.equals("minecraft") || path.startsWith("builtin/")) return;
        String resource = "assets/" + ns + "/" + folder + path + extension;
        if (!prefix.isEmpty() && LOADER.getResource(prefix + resource) != null) return;
        if (LOCAL_NAMESPACES.contains(ns)) exists(resource, source);
    }
    private static void exists(String resource, String source) {
        if (LOADER.getResource(resource) == null) throw new AssertionError(source + " refers to missing " + resource);
    }
}
