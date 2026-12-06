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
 * K卡展示柜模型数据（M5.5）：{@code 闪卡/kcard_display_cabinet.glb} 离线烘焙成四边形。
 *
 * 数据源：{@code assets/western_cowboy/kcard_cabinet.txt}（tools/bake_kcard_cabinet.py 生成），
 * 组头 {@code # group <id> <mode> <r> <g> <b> <a> <textureRL>} 连续排列，随后每行 21 字段 =
 * 组号 + 4×(x y z u v)；坐标为「方块中心为原点、方块底面 y=0」的模型局部坐标（单位=格）。
 *
 * 与网站方块的两个差异（M5.5 实施锁定）：
 * <ul>
 *   <li>材质色从 GLB 烘进顶点色（GLB 无贴图，7 个纯 PBR 材质；白贴图占位）→ 组带 rgba 颜色；</li>
 *   <li>三态 mode：opaque（世界光）/ fullbright（射灯与柜内卡片，常亮）/ translucent（玻璃，
 *       渲染时放在最后批次，先画完不透明再混合）。</li>
 * </ul>
 *
 * 渲染器（KcardCabinetRenderer）与客户端补命中（KcardCabinetClickHandler 的射线-四边形求交）
 * 共用这一份数据。解析失败只记日志并返回空模型，绝不崩。
 */
public final class KcardCabinetData {

    /** 单个四边形：4 个顶点（模型局部坐标）+ 4 组 UV + 面法线（渲染光照用）。 */
    public static final class Poly {
        public final float[] pos = new float[12];
        public final float[] uv = new float[8];
        public float nx;
        public float ny = 1f;
        public float nz;
    }

    /** 一个材质分组：同一材质（贴图+颜色+模式）的所有四边形 = 一个渲染批次。 */
    public static final class Group {
        private final ResourceLocation texture;
        private final List<Poly> quads;
        private final boolean fullbright;
        private final boolean translucent;
        private final float r;
        private final float g;
        private final float b;
        private final float a;

        Group(ResourceLocation texture, List<Poly> quads,
              boolean fullbright, boolean translucent, float r, float g, float b, float a) {
            this.texture = texture;
            this.quads = quads;
            this.fullbright = fullbright;
            this.translucent = translucent;
            this.r = r;
            this.g = g;
            this.b = b;
            this.a = a;
        }

        public ResourceLocation texture() {
            return this.texture;
        }

        public List<Poly> quads() {
            return this.quads;
        }

        /** 常亮组（两盏射灯 + 柜内四张卡）：夜里也能看清。 */
        public boolean fullbright() {
            return this.fullbright;
        }

        /** 玻璃组：批次排在最后（先不透明后混合）。 */
        public boolean translucent() {
            return this.translucent;
        }

        public float r() { return this.r; }
        public float g() { return this.g; }
        public float b() { return this.b; }
        public float a() { return this.a; }
    }

    /**
     * 展示位 / 铭牌锚点（10-06 起由烘焙脚本导出；模型局部坐标，单位=格）。
     *
     * <p>行格式：{@code # slot <i> cx cy cz rx ry rz ux uy uz nx ny nz w h}
     * （中心 + right + up + normal + 宽高；轴一律 (1,0,0)/(0,1,0)/(0,0,1)）。
     * 卡片由 mod 运行时按 BE 状态绘制（KcardCabinetSlotDraw），烘焙不再含卡片。
     */
    public static final class Anchor {
        public final int index;
        public final float cx;
        public final float cy;
        public final float cz;
        public final float rx, ry, rz;
        public final float ux, uy, uz;
        public final float nx, ny, nz;
        public final float w;
        public final float h;

        Anchor(int index, float[] v) {
            this.index = index;
            this.cx = v[0];
            this.cy = v[1];
            this.cz = v[2];
            this.rx = v[3];
            this.ry = v[4];
            this.rz = v[5];
            this.ux = v[6];
            this.uy = v[7];
            this.uz = v[8];
            this.nx = v[9];
            this.ny = v[10];
            this.nz = v[11];
            this.w = v[12];
            this.h = v[13];
        }
    }

    /** 烘焙结果：分组（数组序 = 渲染批次序）+ 局部包围盒（minX minY minZ maxX maxY maxZ）+ 锚点。 */
    public static final class Model {
        private static final Group[] NO_GROUPS = new Group[0];
        private static final Anchor[] NO_ANCHORS = new Anchor[0];
        private final Group[] groups;
        private final float[] bounds;
        private final Anchor[] slots;
        private final Anchor[] plates;

        Model(Group[] groups, float[] bounds, Anchor[] slots, Anchor[] plates) {
            this.groups = groups;
            this.bounds = bounds;
            this.slots = slots;
            this.plates = plates;
        }

        public Group[] groups() {
            return this.groups;
        }

        public float[] bounds() {
            return this.bounds;
        }

        /** 六个展示位锚点（0/1/2 上层左中右、3/4/5 下层左中右）；旧数据文件缺锚点时为空数组。 */
        public Anchor[] slots() {
            return this.slots;
        }

        /** 六块铭牌锚点（与 slots 索引一一对应；顶边恒在卡底边之下 → 构造性不遮挡）。 */
        public Anchor[] plates() {
            return this.plates;
        }

        public boolean isEmpty() {
            return this.groups.length == 0;
        }
    }

    /**
     * 兜底包围盒：与 kcard_cabinet.txt 头部 bounds 一致（烘焙自 GLB，缩放后占地精确 1×1、高 1.6557）。
     * 即使模型文件缺失，补命中也能覆盖整个柜体。
     */
    private static final float[] FALLBACK_BOUNDS = {-0.5f, 0f, -0.5f, 0.5f, 1.655689f, 0.5f};

    private static final String RES_PATH = "/assets/" + NpcAiMod.MOD_ID + "/kcard_cabinet.txt";

    private static volatile Model cache;

    private KcardCabinetData() {}

    public static Model get() {
        Model local = cache;
        if (local == null) {
            synchronized (KcardCabinetData.class) {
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
        try (InputStream in = KcardCabinetData.class.getResourceAsStream(RES_PATH)) {
            if (in == null) {
                NpcAiLog.LOGGER.warn("[kcard] 展示柜模型缺失：{}", RES_PATH);
                return new Model(Model.NO_GROUPS, FALLBACK_BOUNDS, Model.NO_ANCHORS, Model.NO_ANCHORS);
            }
            return parse(new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8)));
        } catch (Exception e) {
            NpcAiLog.LOGGER.warn("[kcard] 展示柜模型解析失败（按空模型处理）", e);
            return new Model(Model.NO_GROUPS, FALLBACK_BOUNDS, Model.NO_ANCHORS, Model.NO_ANCHORS);
        }
    }

    private static Model parse(BufferedReader reader) throws Exception {
        float[] bounds = FALLBACK_BOUNDS.clone();
        // 组头 -> 组（LinkedHashMap 保序 = 文件顺序 = 批次顺序）；四边形按组号回填。
        Map<Integer, List<Poly>> quadsById = new LinkedHashMap<>();
        Map<Integer, ResourceLocation> texById = new LinkedHashMap<>();
        Map<Integer, String> modeById = new LinkedHashMap<>();
        Map<Integer, float[]> colorById = new LinkedHashMap<>();
        Map<Integer, Anchor> slotsById = new LinkedHashMap<>();
        Map<Integer, Anchor> platesById = new LinkedHashMap<>();
        String line;
        while ((line = reader.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty()) continue;
            if (line.charAt(0) == '#') {
                String[] head = line.substring(1).trim().split("\\s+");
                if (head.length == 7 && "bounds".equals(head[0])) {
                    for (int i = 0; i < 6; i++) bounds[i] = Float.parseFloat(head[i + 1]);
                } else if (head.length == 8 && "group".equals(head[0])) {
                    int id = Integer.parseInt(head[1]);
                    modeById.put(id, head[2]);
                    colorById.put(id, new float[]{
                        Integer.parseInt(head[3]) / 255f, Integer.parseInt(head[4]) / 255f,
                        Integer.parseInt(head[5]) / 255f, Integer.parseInt(head[6]) / 255f});
                    texById.put(id, ResourceLocation.parse(head[7]));
                    quadsById.computeIfAbsent(id, k -> new ArrayList<>());
                } else if (head.length == 16 && ("slot".equals(head[0]) || "plate".equals(head[0]))) {
                    // # slot|plate <i> cx cy cz rx ry rz ux uy uz nx ny nz w h（14 个数值）
                    int idx = Integer.parseInt(head[1]);
                    float[] v = new float[14];
                    for (int i = 0; i < 14; i++) v[i] = Float.parseFloat(head[i + 2]);
                    (("slot".equals(head[0])) ? slotsById : platesById).put(idx, new Anchor(idx, v));
                }
                continue;
            }
            String[] f = line.split("\\s+");
            if (f.length != 21) continue;
            List<Poly> list = quadsById.get(Integer.parseInt(f[0]));
            if (list == null) continue;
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
            list.add(poly);
        }

        List<Group> groups = new ArrayList<>(quadsById.size());
        for (Map.Entry<Integer, List<Poly>> e : quadsById.entrySet()) {
            int id = e.getKey();
            String mode = modeById.getOrDefault(id, "opaque");
            float[] c = colorById.getOrDefault(id, new float[]{1f, 1f, 1f, 1f});
            groups.add(new Group(texById.get(id), e.getValue(),
                "fullbright".equals(mode), "translucent".equals(mode),
                c[0], c[1], c[2], c[3]));
        }
        Anchor[] slots = slotsById.values().toArray(new Anchor[0]);
        Anchor[] plates = platesById.values().toArray(new Anchor[0]);
        NpcAiLog.LOGGER.info("[kcard] 展示柜模型已载入：{} 组 / {} 面 / {} 槽锚点 / {} 铭牌锚点",
            groups.size(), quadsById.values().stream().mapToInt(List::size).sum(),
            slots.length, plates.length);
        return new Model(groups.toArray(new Group[0]), bounds, slots, plates);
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
