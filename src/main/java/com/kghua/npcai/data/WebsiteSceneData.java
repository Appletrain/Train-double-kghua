package com.kghua.npcai.data;

import com.kghua.npcai.NpcAiMod;
import com.kghua.npcai.NpcAiLog;
import net.minecraft.resources.ResourceLocation;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 网站方块场景模型数据（09-14 改版：整个 GLB 场景 1:1 烘焙成四边形）。
 *
 * 数据源：{@code assets/western_cowboy/website_scene.txt}（由 tools/bake_website_model.py 离线烘焙，
 * 每行一个四边形 = {@code tex x y z u v} ×4，坐标为「方块中心为原点、方块底面 y=0」的模型局部坐标，
 * 模型 1:1 真实比例、会超出 1×1 格子）。
 *
 * 渲染器（WebsiteSceneRenderer）与客户端补命中（WebsiteBlockClickHandler 的射线-三角形求交）
 * 共用这一份数据，重新烘焙后两侧自动同步，不必改代码。解析失败只记日志并返回空模型，绝不崩。
 */
public final class WebsiteSceneData {

    /** 单个四边形：4 个顶点（模型局部坐标）+ 4 组 UV + 面法线（渲染光照用）。 */
    public static final class Poly {
        public final float[] pos = new float[12];
        public final float[] uv = new float[8];
        public float nx;
        public float ny = 1f;
        public float nz;
    }

    /** 一个贴图分组：同一张贴图的所有四边形（渲染时同一个 RenderType 批次）。 */
    public static final class Group {
        private final ResourceLocation texture;
        private final List<Poly> quads;
        private final boolean fullbright;

        Group(ResourceLocation texture, List<Poly> quads, boolean fullbright) {
            this.texture = texture;
            this.quads = quads;
            this.fullbright = fullbright;
        }

        public ResourceLocation texture() {
            return this.texture;
        }

        public List<Poly> quads() {
            return this.quads;
        }

        /** 常亮组（标牌「点击↓前往列车小网站」）：夜里也能看清文字。 */
        public boolean fullbright() {
            return this.fullbright;
        }
    }

    /** 烘焙结果：分组 + 局部包围盒（minX minY minZ maxX maxY maxZ，含锚点偏移后坐标）。 */
    public static final class Model {
        private static final Group[] NO_GROUPS = new Group[0];
        private final Group[] groups;
        private final float[] bounds;

        Model(Group[] groups, float[] bounds) {
            this.groups = groups;
            this.bounds = bounds;
        }

        public Group[] groups() {
            return this.groups;
        }

        public float[] bounds() {
            return this.bounds;
        }

        public boolean isEmpty() {
            return this.groups.length == 0;
        }
    }

    /**
     * 兜底包围盒：与 website_scene.txt 头部的 bounds 一致（由 tools/bake_website_model.py 生成）。
     * 即使模型文件缺失，方块也能给出覆盖整模型的命中范围，右键照常可用。
     */
    private static final float[] FALLBACK_BOUNDS = {-1.0796f, -0.0334f, -1.0018f, 1.0796f, 2.1961f, 1.0018f};

    private static final String RES_PATH = "/assets/" + NpcAiMod.MOD_ID + "/website_scene.txt";

    private static volatile Model cache;

    private WebsiteSceneData() {}

    public static Model get() {
        Model local = cache;
        if (local == null) {
            synchronized (WebsiteSceneData.class) {
                local = cache;
                if (local == null) {
                    local = load();
                    cache = local;
                }
            }
        }
        return local;
    }

    private static Model load() {
        try (InputStream in = WebsiteSceneData.class.getResourceAsStream(RES_PATH)) {
            if (in == null) {
                NpcAiLog.LOGGER.warn("[website] 场景模型缺失：{}", RES_PATH);
                return new Model(Model.NO_GROUPS, FALLBACK_BOUNDS);
            }
            return parse(new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8)));
        } catch (Exception e) {
            NpcAiLog.LOGGER.warn("[website] 场景模型解析失败（按空模型处理）", e);
            return new Model(Model.NO_GROUPS, FALLBACK_BOUNDS);
        }
    }

    private static Model parse(BufferedReader reader) throws Exception {
        float[] bounds = FALLBACK_BOUNDS.clone();
        int canvasTex = -1;
        // 按贴图下标分组（LinkedHashMap 保序，渲染批次稳定）
        Map<Integer, List<Poly>> byTex = new LinkedHashMap<>();
        String line;
        while ((line = reader.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty()) continue;
            if (line.charAt(0) == '#') {
                // 头部注释：# bounds minx miny minz maxx maxy maxz / # canvas <tex>
                String[] head = line.substring(1).trim().split("\\s+");
                if (head.length == 7 && "bounds".equals(head[0])) {
                    for (int i = 0; i < 6; i++) bounds[i] = Float.parseFloat(head[i + 1]);
                } else if (head.length == 2 && "canvas".equals(head[0])) {
                    canvasTex = Integer.parseInt(head[1]);
                }
                continue;
            }
            String[] f = line.split("\\s+");
            if (f.length != 21) continue;
            int tex = Integer.parseInt(f[0]);
            Poly poly = new Poly();
            for (int v = 0; v < 4; v++) {
                int b = 1 + v * 5;
                poly.pos[v * 3] = Float.parseFloat(f[b]);
                poly.pos[v * 3 + 1] = Float.parseFloat(f[b + 1]);
                poly.pos[v * 3 + 2] = Float.parseFloat(f[b + 2]);
                poly.uv[v * 2] = Float.parseFloat(f[b + 3]);
                poly.uv[v * 2 + 1] = Float.parseFloat(f[b + 4]);
            }
            computeNormal(poly);
            byTex.computeIfAbsent(tex, k -> new ArrayList<>()).add(poly);
        }

        List<Group> groups = new ArrayList<>(byTex.size());
        for (Map.Entry<Integer, List<Poly>> e : byTex.entrySet()) {
            int tex = e.getKey();
            ResourceLocation rl = ResourceLocation.fromNamespaceAndPath(NpcAiMod.MOD_ID,
                "textures/block/website_scene_" + tex + ".png");
            groups.add(new Group(rl, e.getValue(), tex == canvasTex));
        }
        NpcAiLog.LOGGER.info("[website] 场景模型已载入：{} 组 / {} 面 / 画布贴图 {}",
            groups.size(), byTex.values().stream().mapToInt(List::size).sum(), canvasTex);
        return new Model(groups.toArray(new Group[0]), bounds);
    }

    /** 面法线：四边形用对角线叉乘（对退化四边形回退到相邻两边），仅供渲染光照用。 */
    private static void computeNormal(Poly p) {
        float a1 = p.pos[6] - p.pos[0];
        float a2 = p.pos[7] - p.pos[1];
        float a3 = p.pos[8] - p.pos[2];
        float b1 = p.pos[9] - p.pos[3];
        float b2 = p.pos[10] - p.pos[4];
        float b3 = p.pos[11] - p.pos[5];
        float nx = a2 * b3 - a3 * b2;
        float ny = a3 * b1 - a1 * b3;
        float nz = a1 * b2 - a2 * b1;
        if (nx * nx + ny * ny + nz * nz < 1e-12f) {
            float c1 = p.pos[3] - p.pos[0];
            float c2 = p.pos[4] - p.pos[1];
            float c3 = p.pos[5] - p.pos[2];
            nx = a2 * c3 - a3 * c2;
            ny = a3 * c1 - a1 * c3;
            nz = a1 * c2 - a2 * c1;
        }
        float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (len < 1e-9f) {
            p.nx = 0f;
            p.ny = 1f;
            p.nz = 0f;
            return;
        }
        p.nx = nx / len;
        p.ny = ny / len;
        p.nz = nz / len;
    }
}
