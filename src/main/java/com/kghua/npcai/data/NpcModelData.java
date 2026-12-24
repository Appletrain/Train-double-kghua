package com.kghua.npcai.data;

import com.kghua.npcai.NpcAiMod;
import com.kghua.npcai.NpcAiLog;
import net.minecraft.resources.ResourceLocation;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 模型 NPC 数据（S3，批次四）：{@code npc模型动画/玩手机摸鱼.bbmodel} 离线烘焙成「骨骼树 + 四边形」。
 *
 * <p>数据源：{@code assets/western_cowboy/npc_model.txt}（tools/bake_npc_model.py 生成；
 * verify_npc_model.py 校验「txt 忠实于源」）。行格式：
 * <ul>
 *   <li>{@code # bounds x0 y0 z0 x1 y1 z1}（格，模型局部：方块中心为原点、底面 y=0、正面 −z）；</li>
 *   <li>{@code # anim <length秒> <loop>}；{@code # units rot=deg pos=px scale=1 time=s bone=blk}
 *       （单位说明行——position 通道值以 px 存放，运行时乘 {@link #POS_UNIT}）；
 *       {@code loop} 字段即 loopNeighbor 门（"loop" 精确判定；"once"/其它一律 false）；</li>
 *   <li>{@code # bone <id> <parent|-1> <px> <py> <pz> [name]}（枢轴，格；DFS 序、父先于子）；</li>
 *   <li>{@code # srot <boneId> <rx> <ry> <rz>}（3.4.17 可选：Blockbench 组静态 rotation，
 *       动画角在其上逐轴相加；缺省 0）；</li>
 *   <li>{@code # track <boneId> <pos|rot|scale> <n> [t x y z <interp>]×n}（时间秒；解析后
 *       构造期稳定排序——等时保文件序；interp ∈ catmullrom | linear | step）；</li>
 *   <li>{@code # group <gid> <mode> <r> <g> <b> <a> <textureRL>} 与 {@code # part <gid> <boneId>}
 *       （组=骨×贴图首现序；每个四边形的骨骼归属走 # part）；</li>
 *   <li>四边形行 21 字段 = 组号 + 4×(x y z u v)。</li>
 * </ul>
 *
 * <p><b>单位校准开关</b>：{@link #POS_UNIT}=1/16（烘焙 txt 的 position 通道是 px，bbmodel 原生量纲）。
 * 三处必须同一常量的求值规则（bake_npc_model.py / preview_npc_model.py / NpcModelRenderer），
 * 实机以「玩手机」姿态对照 Blockbench 预览校准，不靠猜。
 *
 * <p><b>通道求值 = Blockbench 5.2.1 精确复刻</b>（2026-10-06 修复批；参考实现 tools/bb_anim.py，
 * 四方同规：本类 / bake / preview / bb_anim；数值一致性由 tools/verify_npc_anim.py 的
 * 966 点 A/B〔Java harness dump ↔ Python〕钉死）。逐行等价纪律：全程 double、运算次序照抄
 * （不做 FMA/重结合）、仅渲染出口 cast float：
 * <ul>
 *   <li>o=最后一个 time &lt; a 的键（严格）、r=第一个 time ≥ a 的键；h=(a−s)/(l−s)；eps=1/1200。</li>
 *   <li>分支序（Blockbench 原文序）：|o.time−a|&lt;eps→o；|r.time−a|&lt;eps→r；
 *       o.interp==step→o；o 存在∧r 缺→o（末键后保持）；o 缺∧r 存在→r（首键前保持）；
 *       <b>任一侧 catmullrom→样条</b>；其余→lerp(o,r,h)（兜底同式）。区间外不环绕。</li>
 *   <li>样条（getCatmullromLerp 复刻）：E=全键升序；y=首个与 o 等时的索引（firstEq）；
 *       T=E[y−1]（缺失且 loopNeighbor∧n≥3 → E[n−2] 环绕替代）、
 *       B=E[y+2]（缺失且 loopNeighbor∧n≥3 → E[1] 环绕替代，否则无 —— 3.4.82 修）；
 *       控制点 [T?,o,r,B?]；c=(h+(T存在?1:0))/(len(pts)−1)；均匀 Catmull-Rom（three.js
 *       SplineCurve，tension 0.5）取取值分量：p=(len−1)c、i0=⌊p⌋、w=p−⌊p⌋、p0..p3 索引夹取。</li>
 *   <li>与旧实现（左端键决定整段+端点夹取+len≥3 门）的确定性差异点：左 linear 右 CR 段
 *       （源文件 IPHONE6 scale [4→4.5]）、n=2 退化样条（Left Arm pos/scale）、loop 首段邻位
 *       替代（每圈接缝速度连续）、单键轨 head/tail（Head/Body 五条）。全部以 Blockbench 为准。</li>
 * </ul>
 *
 * <p>时间：{@link #animTime(long, float)} 共享助手（渲染器与补命中同一公式；double 求和先于
 * 取模，避免 gameTime 超 2²⁴ ticks 后 tickDelta 被 float 吞掉 → 动画降 20Hz 台阶）。
 * {@link #PHASE_SECONDS}=0：不随机错相——从动画起点播放（源文件语义；旧随机相位是实机反馈
 * 「不是源动画 / 手机凭空出现消失」的根因）。要恢复多 NPC 错开再调大，但渲染与补命中必须同值。
 *
 * <p>解析失败只记日志并按空模型降级（渲染直接不画），绝不崩。
 */
public final class NpcModelData {

    /** position 通道 px→格（三处同源常量：bake/preview/NpcModelRenderer）。 */
    public static final float POS_UNIT = 1.0F / 16.0F;

    /** 轨道通道编号（Track.channel）。 */
    public static final int CHAN_POS = 0;
    public static final int CHAN_ROT = 1;
    public static final int CHAN_SCALE = 2;

    /** Blockbench 键上吸附阈值（bb_anim.EPS 同值）。 */
    public static final double EPS = 1.0 / 1200.0;

    /** 同屏相位（秒）：0=全部从动画起点播放；渲染器与补命中必须同值（姿态一致性）。 */
    public static final float PHASE_SECONDS = 0f;

    // ─────────────────── 分支码与名字表（与 bb_anim.BR_* 逐字一致；dump/校验 harness 用） ───────────────────
    public static final byte BR_O = 0;
    public static final byte BR_R = 1;
    public static final byte BR_STEP = 2;
    public static final byte BR_TAIL = 3;
    public static final byte BR_HEAD = 4;
    public static final byte BR_CR = 5;
    public static final byte BR_LERP = 6;
    public static final byte BR_NONE = 7;
    private static final String[] BR_NAMES = {"o", "r", "step", "tail", "head", "cr", "lerp", "none"};

    /** 分支码 → 标签（与 bb_anim dump 的 br 列逐字一致）。 */
    public static String branchName(byte br) {
        return br >= 0 && br < BR_NAMES.length ? BR_NAMES[br] : "none";
    }

    /** 通道编号 → 名字（与 txt 写法一致；dump 排序 chan 字符串序 pos<rot<scale = 0<1<2）。 */
    public static String channelName(int channel) {
        switch (channel) {
            case CHAN_POS: return "pos";
            case CHAN_ROT: return "rot";
            case CHAN_SCALE: return "scale";
            default: return "?";
        }
    }

    /** 单个四边形：4 顶点（模型局部坐标，格）+ 4 组 UV + 面法线（渲染光照用）。 */
    public static final class Poly {
        public final float[] pos = new float[12];
        public final float[] uv = new float[8];
        public float nx;
        public float ny = 1f;
        public float nz;
    }

    /** 一个材质分组（=骨×贴图；同一组 = 一个渲染批次）。 */
    public static final class Group {
        private final int gid;
        private final int boneId;
        private final ResourceLocation texture;
        private final List<Poly> quads;
        private final boolean fullbright;
        private final boolean translucent;
        private final float r;
        private final float g;
        private final float b;
        private final float a;

        Group(int gid, int boneId, ResourceLocation texture, List<Poly> quads,
              boolean fullbright, boolean translucent, float r, float g, float b, float a) {
            this.gid = gid;
            this.boneId = boneId;
            this.texture = texture;
            this.quads = quads;
            this.fullbright = fullbright;
            this.translucent = translucent;
            this.r = r;
            this.g = g;
            this.b = b;
            this.a = a;
        }

        public int gid() { return this.gid; }
        public int boneId() { return this.boneId; }
        public ResourceLocation texture() { return this.texture; }
        public List<Poly> quads() { return this.quads; }
        public boolean fullbright() { return this.fullbright; }
        public boolean translucent() { return this.translucent; }
        public float r() { return this.r; }
        public float g() { return this.g; }
        public float b() { return this.b; }
        public float a() { return this.a; }
    }

    /**
     * 一根骨骼：枢轴（格，模型局部）+ 父索引（−1=根）+ 子索引表（DFS，父先于子）。
     *
     * <p>{@code name} 为 3.3.4 新增的可选字段（{@code # bone} 第 7 字段，空格已换成下划线）。
     * 旧的 NPC 模型 txt 没有该字段，解析为 null；监守者出场/攻击靠名字找 Head/Right_Arm/Left_Arm。
     */
    public static final class Bone {
        private final int id;
        private final int parent;
        private final float px;
        private final float py;
        private final float pz;
        private final String name;
        /** 静态旋转（deg，# srot；Blockbench 组 rotation，动画角在其上逐轴相加）。 */
        private float srotX, srotY, srotZ;
        private int[] children = new int[0];

        Bone(int id, int parent, float px, float py, float pz, String name) {
            this.id = id;
            this.parent = parent;
            this.px = px;
            this.py = py;
            this.pz = pz;
            this.name = name;
        }

        void setStaticRotation(float x, float y, float z) {
            this.srotX = x;
            this.srotY = y;
            this.srotZ = z;
        }

        public int id() { return this.id; }
        public int parent() { return this.parent; }
        public float pivotX() { return this.px; }
        public float pivotY() { return this.py; }
        public float pivotZ() { return this.pz; }
        public float staticRotX() { return this.srotX; }
        public float staticRotY() { return this.srotY; }
        public float staticRotZ() { return this.srotZ; }
        /** 骨骼名（可选；旧数据为 null）。 */
        public String name() { return this.name; }
        public int[] children() { return this.children; }
    }

    /**
     * 一个通道轨道：关键帧序列（t 秒；xyz 原样单位——pos=px/rot=deg/scale=1）。
     *
     * <p>2026-10-06 精确复刻：数值全程 double、interp 逐键 byte（catmullrom/linear/step）、
     * 构造期 boxed-index 稳定排序（等时保文件序——bbmodel 5 条轨文件内非升序）。
     */
    public static final class Track {
        public static final byte INTERP_LINEAR = 0;
        public static final byte INTERP_CATMULLROM = 1;
        public static final byte INTERP_STEP = 2;

        private final int boneId;
        private final int channel;
        private final boolean loopNeighbor;
        private final int n;
        private final double[] time;
        private final double[] x;
        private final double[] y;
        private final double[] z;
        private final byte[] interp;

        Track(int boneId, int channel, boolean loopNeighbor,
              double[] time, double[] x, double[] y, double[] z, byte[] interp) {
            this.boneId = boneId;
            this.channel = channel;
            this.loopNeighbor = loopNeighbor;
            this.n = time.length;
            // 稳定排序：TimSort（等时保文件序）；bbmodel 源文件存在非升序轨（5 条）
            Integer[] order = new Integer[this.n];
            for (int i = 0; i < this.n; i++) order[i] = i;
            Arrays.sort(order, (a, b) -> Double.compare(time[a], time[b]));
            this.time = new double[this.n];
            this.x = new double[this.n];
            this.y = new double[this.n];
            this.z = new double[this.n];
            this.interp = new byte[this.n];
            for (int i = 0; i < this.n; i++) {
                int j = order[i];
                this.time[i] = time[j];
                this.x[i] = x[j];
                this.y[i] = y[j];
                this.z[i] = z[j];
                this.interp[i] = interp[j];
            }
        }

        public int boneId() { return this.boneId; }
        public int channel() { return this.channel; }
        public int keyCount() { return this.n; }
        public double timeAt(int i) { return this.time[i]; }
        /** loop 邻位替代门（# anim 第三字段 == "loop" 的精确判定；与播放环绕无关）。 */
        public boolean loopNeighbor() { return this.loopNeighbor; }
        /** 第 i 键的插值类型字节（INTERP_*）。 */
        public byte interpAt(int i) { return this.interp[i]; }
    }

    /** 烘焙结果：骨骼树（DFS 序）+ 分组（文件序=渲染批次序）+ 轨道表 + 动画时长/循环 + 包围盒。 */
    public static final class Model {
        private static final Bone[] NO_BONES = new Bone[0];
        private static final Group[] NO_GROUPS = new Group[0];
        private static final Track[] NO_TRACKS = new Track[0];
        private final Bone[] bones;
        private final Group[] groups;
        private final Group[][] groupsByBone;
        private final Track[] posTracks;
        private final Track[] rotTracks;
        private final Track[] scaleTracks;
        private final Track[] allTracks;
        private final double length;
        private final boolean loop;
        private final float[] bounds;

        Model(Bone[] bones, Group[] groups, Group[][] groupsByBone,
              Track[] posTracks, Track[] rotTracks, Track[] scaleTracks,
              double length, boolean loop, float[] bounds) {
            this.bones = bones;
            this.groups = groups;
            this.groupsByBone = groupsByBone;
            this.posTracks = posTracks;
            this.rotTracks = rotTracks;
            this.scaleTracks = scaleTracks;
            this.length = length;
            this.loop = loop;
            this.bounds = bounds;
            // 全轨道按 (boneId, channel) 升序（= bb_anim dump 的轨道顺序：bid 升序 × pos<rot<scale）
            List<Track> all = new ArrayList<>();
            for (Track t : posTracks) if (t != null) all.add(t);
            for (Track t : rotTracks) if (t != null) all.add(t);
            for (Track t : scaleTracks) if (t != null) all.add(t);
            all.sort((a, b) -> a.boneId != b.boneId
                ? Integer.compare(a.boneId, b.boneId) : Integer.compare(a.channel, b.channel));
            this.allTracks = all.toArray(new Track[0]);
        }

        public Bone[] bones() { return this.bones; }
        public Group[] groups() { return this.groups; }
        /** 某骨骼携带的分组（渲染时在骨骼姿态栈内绘制）。 */
        public Group[] groupsOf(int boneId) {
            return boneId >= 0 && boneId < this.groupsByBone.length && this.groupsByBone[boneId] != null
                ? this.groupsByBone[boneId] : NO_GROUPS;
        }

        /** 轨道查询（channel = CHAN_POS/CHAN_ROT/CHAN_SCALE）；无该通道返回 null（取默认值）。 */
        public Track track(int boneId, int channel) {
            Track[] table;
            switch (channel) {
                case CHAN_POS: table = this.posTracks; break;
                case CHAN_ROT: table = this.rotTracks; break;
                case CHAN_SCALE: table = this.scaleTracks; break;
                default: return null;
            }
            return boneId >= 0 && boneId < table.length ? table[boneId] : null;
        }

        /** 全部轨道，按 (boneId, channel) 升序（dump/校验 harness 用；渲染路径不用）。 */
        public Track[] allTracks() { return this.allTracks; }

        public double length() { return this.length; }
        public boolean loop() { return this.loop; }
        public float[] bounds() { return this.bounds; }
        public boolean isEmpty() { return this.bones.length == 0 || this.groups.length == 0; }
    }

    /**
     * 兜底包围盒：与 npc_model.txt 头部 bounds 一致（静止姿态：占地 1×1 内、高约 2.03）。
     * 模型文件缺失时的补命中/交互距离兜底用。
     */
    private static final float[] FALLBACK_BOUNDS =
        {-0.515625f, -0.015625f, -0.28125f, 0.515625f, 2.03125f, 0.28125f};

    private static final String RES_PATH = "/assets/" + NpcAiMod.MOD_ID + "/npc_model.txt";

    /** 接待 NPC 模型（tools/bake_reception_model.py 烘焙自 接待动画22s.bbmodel）。 */
    public static final ResourceLocation RECEPTION_MODEL_ID =
        ResourceLocation.fromNamespaceAndPath(NpcAiMod.MOD_ID, "npc_reception.txt");

    private static volatile Model cache;

    /** 3.3.4：按资源路径缓存的额外模型（监守者出场 wide/slim、攻击轨道）。 */
    private static final Map<ResourceLocation, Model> EXTRA_CACHE = new ConcurrentHashMap<>();

    private NpcModelData() {}

    public static Model get() {
        Model local = cache;
        if (local == null) {
            synchronized (NpcModelData.class) {
                local = cache;
                if (local == null) {
                    local = load(RES_PATH);
                    cache = local;
                }
            }
        }
        return local;
    }

    /**
     * 按资源 id 载入额外模型（如 {@code western_cowboy:npc_emerge.txt}），带缓存。
     * 失败时返回空模型（不抛异常），调用方按 isEmpty()/bones().length 自行降级。
     */
    public static Model get(ResourceLocation id) {
        if (id == null) return empty();
        return EXTRA_CACHE.computeIfAbsent(id,
            key -> load("/assets/" + key.getNamespace() + "/" + key.getPath()));
    }

    /** 直接解析指定路径的烘焙模型（不写入全局静态缓存，供按需资产加载器托管生命周期）。 */
    public static Model loadUncached(ResourceLocation id) {
        if (id == null) return empty();
        return load("/assets/" + id.getNamespace() + "/" + id.getPath());
    }

    /** 查询已缓存的额外模型（不触发同步解析）。 */
    public static Model getCached(ResourceLocation id) {
        return id == null ? null : EXTRA_CACHE.get(id);
    }

    /** 将外部按需加载的模型写入缓存或替换旧条目。 */
    public static void putCached(ResourceLocation id, Model model) {
        if (id != null && model != null) {
            EXTRA_CACHE.put(id, model);
        }
    }

    /** 驱逐单个额外模型缓存条目。 */
    public static void evict(ResourceLocation id) {
        if (id != null) {
            EXTRA_CACHE.remove(id);
        }
    }

    /** 释放全部烘焙模型静态缓存（断线/切换会话时调用）。 */
    public static void clearAllCaches() {
        cache = null;
        EXTRA_CACHE.clear();
    }

    private static Model load(String resPath) {
        try (InputStream in = NpcModelData.class.getResourceAsStream(resPath)) {
            if (in == null) {
                NpcAiLog.LOGGER.warn("[npc] 模型数据缺失：{}", resPath);
                return empty();
            }
            return parse(new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8)));
        } catch (Exception e) {
            NpcAiLog.LOGGER.warn("[npc] 模型数据解析失败（按空模型处理）：{}", resPath, e);
            return empty();
        }
    }

    private static Model empty() {
        return new Model(Model.NO_BONES, Model.NO_GROUPS, new Group[0][],
            Model.NO_TRACKS, Model.NO_TRACKS, Model.NO_TRACKS, 0.0, true, FALLBACK_BOUNDS.clone());
    }

    private static Model parse(BufferedReader reader) throws Exception {
        float[] bounds = FALLBACK_BOUNDS.clone();
        double length = 0.0;
        boolean loop = true;
        // 骨骼：LinkedHashMap 保序（文件序=DFS 序）；轨道/分组/四边形先入 map，最后组装。
        Map<Integer, Bone> bonesById = new LinkedHashMap<>();
        Map<Integer, List<Poly>> quadsById = new LinkedHashMap<>();
        Map<Integer, ResourceLocation> texById = new LinkedHashMap<>();
        Map<Integer, String> modeById = new LinkedHashMap<>();
        Map<Integer, float[]> colorById = new LinkedHashMap<>();
        Map<Integer, Integer> boneOfGroup = new LinkedHashMap<>();
        Map<Integer, float[]> staticRot = new LinkedHashMap<>();
        List<Track> tracks = new ArrayList<>();

        String line;
        while ((line = reader.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty()) continue;
            if (line.charAt(0) == '#') {
                String[] head = line.substring(1).trim().split("\\s+");
                if ("bounds".equals(head[0]) && head.length == 7) {
                    for (int i = 0; i < 6; i++) bounds[i] = Float.parseFloat(head[i + 1]);
                } else if ("anim".equals(head[0]) && head.length == 3) {
                    length = Double.parseDouble(head[1]);
                    loop = "loop".equals(head[2]);   // 精确判定（旧 !"once" 把 'hold' 等误当 loop——隐患修正）
                } else if ("bone".equals(head[0]) && (head.length == 6 || head.length == 7)) {
                    int id = Integer.parseInt(head[1]);
                    // 第 7 字段 = 可选骨骼名（3.3.4；旧 NPC txt 只有 6 字段）
                    String name = head.length == 7 ? head[6] : null;
                    bonesById.put(id, new Bone(id, Integer.parseInt(head[2]),
                        Float.parseFloat(head[3]), Float.parseFloat(head[4]), Float.parseFloat(head[5]), name));
                } else if ("track".equals(head[0]) && head.length >= 5) {
                    int bid = Integer.parseInt(head[1]);
                    int chan = channelOf(head[2]);
                    int n = Integer.parseInt(head[3]);
                    if (chan >= 0 && head.length == 4 + n * 5) {   // track bid chan n [t x y z interp]×n（10-06 实机修笔误：原写 5+5n → 轨道全丢 → 无动画）
                        double[] t = new double[n];
                        double[] x = new double[n];
                        double[] y = new double[n];
                        double[] z = new double[n];
                        byte[] ip = new byte[n];
                        for (int i = 0; i < n; i++) {
                            int b = 4 + i * 5;
                            t[i] = Double.parseDouble(head[b]);
                            x[i] = Double.parseDouble(head[b + 1]);
                            y[i] = Double.parseDouble(head[b + 2]);
                            z[i] = Double.parseDouble(head[b + 3]);
                            ip[i] = interpOf(head[b + 4]);
                        }
                        tracks.add(new Track(bid, chan, loop, t, x, y, z, ip));
                    }
                } else if ("group".equals(head[0]) && head.length == 8) {   // group gid mode r g b a texRL = 8 字段（10-06 实机修笔误：原写 9 → 组全丢 → 整模型不渲染）
                    int id = Integer.parseInt(head[1]);
                    modeById.put(id, head[2]);
                    colorById.put(id, new float[]{
                        Integer.parseInt(head[3]) / 255f, Integer.parseInt(head[4]) / 255f,
                        Integer.parseInt(head[5]) / 255f, Integer.parseInt(head[6]) / 255f});
                    texById.put(id, ResourceLocation.parse(head[7]));
                    quadsById.computeIfAbsent(id, k -> new ArrayList<>());
                } else if ("part".equals(head[0]) && head.length == 3) {
                    boneOfGroup.put(Integer.parseInt(head[1]), Integer.parseInt(head[2]));
                } else if ("srot".equals(head[0]) && head.length == 5) {
                    // 3.4.17：组静态旋转（Blockbench 组 rotation；动画角逐轴相加，见渲染器）
                    staticRot.put(Integer.parseInt(head[1]), new float[]{
                        Float.parseFloat(head[2]), Float.parseFloat(head[3]), Float.parseFloat(head[4])});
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

        // 骨骼树：DFS 序（父先于子）→ 子索引表。
        //
        // 3.4.17：txt 里的骨 id 不保证稠密。烘焙器会跳过不可见组（监守者娘 151 骨
        // 占 id 0..224），而运行时数组一律按「稠密下标」索引。旧模型 id 本就 0..N−1，
        // 下面的重映射对它们是恒等；稀疏 id 则先按文件序压成 0..N−1，
        // 父/子/分组/轨道全部改写成稠密下标，渲染路径无需感知。
        Bone[] raw = bonesById.values().toArray(new Bone[0]);
        int idMax = -1;
        for (Bone b : raw) idMax = Math.max(idMax, b.id);
        int[] denseOf = new int[idMax + 1];
        Arrays.fill(denseOf, -1);
        for (int i = 0; i < raw.length; i++) denseOf[raw[i].id] = i;
        Bone[] bones = new Bone[raw.length];
        for (int i = 0; i < raw.length; i++) {
            Bone o = raw[i];
            int parent = o.parent >= 0 && o.parent <= idMax ? denseOf[o.parent] : -1;
            bones[i] = new Bone(i, parent, o.px, o.py, o.pz, o.name);
        }

        List<List<Integer>> childrenTmp = new ArrayList<>();
        for (int i = 0; i < bones.length; i++) childrenTmp.add(new ArrayList<>());
        for (int i = 0; i < bones.length; i++) {
            int parent = bones[i].parent;
            if (parent >= 0) childrenTmp.get(parent).add(i);
        }
        for (int i = 0; i < bones.length; i++) {
            List<Integer> c = childrenTmp.get(i);
            int[] arr = new int[c.size()];
            for (int j = 0; j < arr.length; j++) arr[j] = c.get(j);
            bones[i].children = arr;
        }
        for (Map.Entry<Integer, float[]> e : staticRot.entrySet()) {
            int id = e.getKey();
            if (id < 0 || id > idMax || denseOf[id] < 0) continue;
            float[] r = e.getValue();
            bones[denseOf[id]].setStaticRotation(r[0], r[1], r[2]);
        }

        // 分组（文件序）+ 按骨骼归类。
        List<Group> groups = new ArrayList<>(quadsById.size());
        List<List<Group>> byBoneTmp = new ArrayList<>();
        for (int i = 0; i < bones.length; i++) byBoneTmp.add(new ArrayList<>());
        for (Map.Entry<Integer, List<Poly>> e : quadsById.entrySet()) {
            int gid = e.getKey();
            int bid = boneOfGroup.getOrDefault(gid, -1);
            // 骨 id（txt 原值）→ 稠密下标；对旧模型为恒等，稀疏 id（3.4.17 监守者娘）在这里归一。
            int denseBid = bid >= 0 && bid <= idMax ? denseOf[bid] : -1;
            String mode = modeById.getOrDefault(gid, "cutout");
            float[] c = colorById.getOrDefault(gid, new float[]{1f, 1f, 1f, 1f});
            Group g = new Group(gid, denseBid, texById.get(gid), e.getValue(),
                mode.contains("fullbright"), mode.contains("translucent"), c[0], c[1], c[2], c[3]);
            groups.add(g);
            if (denseBid >= 0) byBoneTmp.get(denseBid).add(g);
        }
        Group[][] groupsByBone = new Group[bones.length][];
        for (int i = 0; i < bones.length; i++) {
            groupsByBone[i] = byBoneTmp.get(i).toArray(new Group[0]);
        }

        // 轨道表：按骨索引拆三通道（同上，先归一成稠密下标）。
        Track[] pos = new Track[bones.length];
        Track[] rot = new Track[bones.length];
        Track[] scale = new Track[bones.length];
        for (Track t : tracks) {
            int dense = t.boneId >= 0 && t.boneId <= idMax ? denseOf[t.boneId] : -1;
            if (dense < 0) continue;
            if (t.channel == CHAN_POS) pos[dense] = t;
            else if (t.channel == CHAN_ROT) rot[dense] = t;
            else if (t.channel == CHAN_SCALE) scale[dense] = t;
        }

        NpcAiLog.LOGGER.info("[npc] 模型已载入：{} 骨 / {} 组 / {} 面 / {} 轨 / 动画 {:.3f}s{}",
            bones.length, groups.size(), quadsById.values().stream().mapToInt(List::size).sum(),
            tracks.size(), length, loop ? " loop" : "");
        return new Model(bones, groups.toArray(new Group[0]), groupsByBone, pos, rot, scale, length, loop, bounds);
    }

    private static int channelOf(String name) {
        switch (name) {
            case "pos": return CHAN_POS;
            case "rot": return CHAN_ROT;
            case "scale": return CHAN_SCALE;
            default: return -1;
        }
    }

    /** interp 记号 → 字节；未知一律 linear（与 bb_anim 行为等价：未知走 lerp 兜底）。 */
    private static byte interpOf(String token) {
        switch (token) {
            case "catmullrom": return Track.INTERP_CATMULLROM;
            case "step": return Track.INTERP_STEP;
            default: return Track.INTERP_LINEAR;
        }
    }

    /** interp 字节 → 记号（dump 的 ip 列；与 txt 原样写法一致）。 */
    private static String interpName(byte ip) {
        switch (ip) {
            case Track.INTERP_CATMULLROM: return "catmullrom";
            case Track.INTERP_STEP: return "step";
            default: return "linear";
        }
    }

    // ─────────────── 通道求值（渲染器 / 客户端补命中 / 预览器 / bb_anim 同一规则，Blockbench-exact） ───────────────

    /**
     * 动画时刻（秒）：{@code t = (gameTime + tickDelta) / 20 + PHASE_SECONDS，再 % length}。
     * <b>先 double 求和后取模</b>：旧式 {@code (gameTime + tickDelta) / 20f} 在 gameTime ≥ 2²⁴
     * （≈9.7 天在线）后 long+float 提升成 float、tickDelta 被吞 → 动画降 20Hz 台阶（实机「一顿一顿」根因）。
     * 渲染器与补命中必须同一公式（补命中传 tickDelta=1 估计「下一 tick 的画面姿态」）。
     */
    public static float animTime(long gameTime, float tickDelta) {
        return animTime(get(), gameTime, tickDelta);
    }

    /** 同一动画时刻公式，但用传入模型自身的 length（接待 NPC 等额外模型）。 */
    public static float animTime(Model model, long gameTime, float tickDelta) {
        double len = model == null ? 0.0 : model.length();
        if (len <= 0.0) return 0f;
        double t = (gameTime + (double) tickDelta) / 20.0 + PHASE_SECONDS;
        t = t % len;
        if (t < 0.0) t += len;
        return (float) t;
    }

    /**
     * 渲染出口：采样一条轨道并写 float[3]；track=null 或空轨不写（调用方先填默认值
     * pos=0/rot=0/scale=1）。数值单位原样（pos=px/rot=deg/scale=1），由调用方换算。
     */
    public static void sampleTrack(Track track, double t, float[] out) {
        sampleTrack(track, t, out, new double[3]);
    }

    /**
     * 渲染热路径出口（3.4.47）：中间值写进调用方复用的 {@code scratch}（长度 ≥3），
     * 免去每根骨骼每帧一个 {@code double[3]} 的分配。
     * {@link #sampleCore} 在所有分支都会写满 {@code out[0..2]}，复用脏数组也安全。
     */
    public static void sampleTrack(Track track, double t, float[] out, double[] scratch) {
        if (track == null || track.keyCount() == 0) return;
        sampleCore(track, t, scratch);
        out[0] = (float) scratch[0];
        out[1] = (float) scratch[1];
        out[2] = (float) scratch[2];
    }

    /**
     * 调试/校验出口（harness dump 用；游戏路径不调用）：双精度求值 → out[3]，返回分支码。
     * 与 bb_anim.Track.sample_full 逐值对应（aba='none'）。
     */
    public static byte debugSample(Track track, double t, double[] out) {
        return sampleCore(track, t, out);
    }

    /** 调试：分支码（bb_anim.Track.branch 的标签经 BR_* ↔ branchName）。 */
    public static byte debugBranch(Track track, double t) {
        double[] d = new double[3];
        return sampleCore(track, t, d);
    }

    /** 调试：严格左键 o 的 interp 记号（无 → "."）——与 bb_anim dump 的 ip 列同义。 */
    public static String debugInterp(Track track, double t) {
        if (track == null || track.keyCount() == 0) return ".";
        int lt = lowerBound(track, t);
        int o = lt - 1;
        return o >= 0 ? interpName(track.interpAt(o)) : ".";
    }

    /** 键数 time < t（bisect_left 语义；o=lt−1、r=lt< n ? lt : −1）。 */
    private static int lowerBound(Track track, double t) {
        int lo = 0, hi = track.keyCount();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (track.timeAt(mid) < t) lo = mid + 1; else hi = mid;
        }
        return lo;
    }

    /** 求值核心（Blockbench-exact；逐行对应 bb_anim.Track.sample_full，aba='none'）。 */
    private static byte sampleCore(Track track, double a, double[] out) {
        if (track == null || track.keyCount() == 0) {
            out[0] = 0.0; out[1] = 0.0; out[2] = 0.0;
            return BR_NONE;
        }
        int n = track.keyCount();
        int lt = lowerBound(track, a);
        int o = lt - 1;                       // o = 最后一个 time < a（严格）
        int r = lt < n ? lt : -1;             // r = 第一个 time >= a（越界 → -1）
        double h = 0.0;
        if (o >= 0 && r >= 0) {
            double span = track.timeAt(r) - track.timeAt(o);
            h = span > 0.0 ? (a - track.timeAt(o)) / span : 0.0;
        }
        // 1) |o.time − a| < eps → o（键上吸附）
        if (o >= 0 && Math.abs(track.timeAt(o) - a) < EPS) {
            return keyValue(track, o, out, BR_O);
        }
        // 2) |r.time − a| < eps → r
        if (r >= 0 && Math.abs(track.timeAt(r) - a) < EPS) {
            return keyValue(track, r, out, BR_R);
        }
        // 3) o.interp == step → o（保持）
        if (o >= 0 && track.interpAt(o) == Track.INTERP_STEP) {
            return keyValue(track, o, out, BR_STEP);
        }
        // 4) o 存在 ∧ r 不存在 → o（末键后保持；不随时间环绕）
        if (o >= 0 && r < 0) {
            return keyValue(track, o, out, BR_TAIL);
        }
        // 5) o 不存在 ∧ r 存在 → r（首键前保持）
        if (o < 0 && r >= 0) {
            return keyValue(track, r, out, BR_HEAD);
        }
        // 6) 两侧都缺失（n>0 时不可达，保留为谱系对齐的守卫）
        if (o < 0) {
            out[0] = 0.0; out[1] = 0.0; out[2] = 0.0;
            return BR_NONE;
        }
        // 7) 任一侧 catmullrom → 样条
        if (track.interpAt(o) == Track.INTERP_CATMULLROM
            || track.interpAt(r) == Track.INTERP_CATMULLROM) {
            crSample(track, o, r, h, out);
            return BR_CR;
        }
        // 8) lerp（linear×{linear,step} 与兜底同式）
        lerpValue(track, o, r, h, out);
        return BR_LERP;
    }

    private static byte keyValue(Track track, int i, double[] out, byte br) {
        out[0] = track.x[i];
        out[1] = track.y[i];
        out[2] = track.z[i];
        return br;
    }

    private static void lerpValue(Track track, int o, int r, double h, double[] out) {
        out[0] = track.x[o] + (track.x[r] - track.x[o]) * h;
        out[1] = track.y[o] + (track.y[r] - track.y[o]) * h;
        out[2] = track.z[o] + (track.z[r] - track.z[o]) * h;
    }

    /**
     * 样条（bb_anim.Track._cr_sample 复刻）：控制点 [T?,o,r,B?]（(time,value) 点列），
     * 均匀 Catmull-Rom 在 c=(h+(T?1:0))/(cnt−1) 处取取值分量。零分配（索引经 seqAt 解析）。
     */
    private static void crSample(Track track, int o, int r, double h, double[] out) {
        int n = track.keyCount();
        // y = firstEq(o)：首个与 o 等时的索引（复刻 E.indexOf(o)）
        int y = o;
        while (y - 1 >= 0 && track.timeAt(y - 1) == track.timeAt(o)) y--;
        // T = E[y−1]（缺失且 loopNeighbor ∧ n≥3 → E[n−2] 环绕替代）
        int tIdx = y - 1;
        if (tIdx < 0) tIdx = (track.loopNeighbor() && n >= 3) ? n - 2 : -1;
        // B = E[y+2]（缺失且 loop ∧ n≥3 → E[1]；★3.4.82 前漏了 loop 门，见下）
        // Blockbench timeline_animators.js：before_plus/after_plus 的环绕替代都包在
        // `if (this.animation.loop == 'loop' && sorted.length >= 3)` 里。旧实现给 T 加了
        // loop 门、B 却无条件回退 E[1]，once 动画最后一段会被一个早期键当第四控制点拽偏
        // （kg 左轮「拿出」1.75→2.5s 枪身 +13.7°，Blockbench 里纹丝不动）。
        int bIdx = y + 2;
        if (bIdx >= n) bIdx = (track.loopNeighbor() && n >= 3) ? 1 : -1;
        int cnt = (tIdx >= 0 ? 1 : 0) + 2 + (bIdx >= 0 ? 1 : 0);
        double c = (h + (tIdx >= 0 ? 1.0 : 0.0)) / (cnt - 1);
        double p = (cnt - 1) * c;
        double pf = Math.floor(p);
        int i0 = (int) pf;
        i0 = Math.max(0, Math.min(i0, cnt - 1));
        double w = p - pf;                    // 小数部分（与 i0 夹取无关：p∈[0,cnt−1]）
        int j0 = Math.max(0, i0 - 1);
        int j1 = i0;
        int j2 = Math.min(cnt - 1, i0 + 1);
        int j3 = Math.min(cnt - 1, i0 + 2);
        int e0 = seqAt(j0, tIdx, o, r, bIdx);
        int e1 = seqAt(j1, tIdx, o, r, bIdx);
        int e2 = seqAt(j2, tIdx, o, r, bIdx);
        int e3 = seqAt(j3, tIdx, o, r, bIdx);
        for (int k = 0; k < 3; k++) {
            double[] arr = k == 0 ? track.x : (k == 1 ? track.y : track.z);
            double v0 = arr[e0];
            double v1 = arr[e1];
            double v2 = arr[e2];
            double v3 = arr[e3];
            out[k] = 0.5 * ((2.0 * v1) + (-v0 + v2) * w
                + (2.0 * v0 - 5.0 * v1 + 4.0 * v2 - v3) * w * w
                + (-v0 + 3.0 * v1 - 3.0 * v2 + v3) * w * w * w);
        }
    }

    /** idxs 序列 = [T?] o r [B?]；返回第 pos 个元素（0 起）的键索引（零分配）。 */
    private static int seqAt(int pos, int tIdx, int o, int r, int bIdx) {
        int i = pos;
        if (tIdx >= 0) {
            if (i == 0) return tIdx;
            i--;
        }
        if (i == 0) return o;
        if (i == 1) return r;
        return bIdx;   // 仅在 bIdx>=0 且 pos<cnt 时可达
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
